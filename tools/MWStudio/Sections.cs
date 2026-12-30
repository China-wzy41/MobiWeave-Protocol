using System;
using System.Collections.Generic;
using System.ComponentModel;
using System.Text.RegularExpressions;

namespace MW {
// Local visual boundaries, never written back to UART or to the raw capture.
// A sequence number identifies a query on one port, not a radio message.
internal sealed class QuerySection : INotifyPropertyChanged {
    public int Number;
    public string Name;
    public bool Latest {get; private set;}
    public string Caption {get {return String.Format("#{0:D3}    {1}",Number,Name);}}
    public event PropertyChangedEventHandler PropertyChanged;
    public QuerySection(int number,string name) {Number=number;Name=name;Latest=true;}
    public void Retire(){
        Latest=false;
        var changed=PropertyChanged;
        if(changed!=null)changed(this,new PropertyChangedEventArgs("Latest"));
    }
}

internal sealed class Sections {
    static readonly Dictionary<string,string> Labels=new Dictionary<string,string>{
        {"status","节点状态"},{"neighbors","直连邻居"},{"routes","路由表"},
        {"queue","待发队列"},{"stats","收发统计"},{"diag","故障诊断"},
        {"links","单播链路"},{"changes","换路记录"},{"studio","状态快照"},
        {"help","命令帮助"},{"paths","候选路径"},{"?","原版快照"}};
    static readonly string[,] Titles={
        {"节点状态","status"},{"直连邻居","neighbors"},{"路由表","routes"},
        {"待发数据","queue"},{"本次启动统计","stats"},{"只读诊断","diag"},
        {"单播链路","links"},{"重试换路","changes"},{"串口命令","help"},{"候选路径","paths"}};
    static string Response(string text){
        if(text.StartsWith("{\"mw\":1,"))return "studio";
        if(text.StartsWith("---- RV"))
            for(int i=0;i<Titles.GetLength(0);i++)
                if(text.Contains(Titles[i,0]))return Titles[i,1];
        return null;
    }
    static readonly Regex Event=new Regex(@"^\d+ n=\d+ [A-Z0-9_]+ a=",RegexOptions.Compiled);
    readonly List<KeyValuePair<string,QuerySection>> pending=new List<KeyValuePair<string,QuerySection>>();
    public QuerySection Latest;
    QuerySection body;
    int serial;
    long lastLine;
    public void Reset(){
        pending.Clear();body=null;
        if(Latest!=null)Latest.Retire();
        Latest=null;
    }
    QuerySection Start(Entry e,string title){
        if(Latest!=null)Latest.Retire();
        e.IsHeader=true;
        Latest=e.Section=new QuerySection(++serial,title);
        return Latest;
    }
    public void Track(Entry e,bool generic) {
        if(e.Tag=="指令"){
            string raw=e.Raw.Trim();
            string cmd=raw.Split(' ','\t')[0].ToLowerInvariant();
            string name;
            if(generic || !Labels.TryGetValue(cmd,out name))name="手动发送";
            var s=Start(e,name);
            if(!generic && Labels.ContainsKey(cmd) && cmd!="?"){
                if(pending.Count>=16)pending.RemoveAt(0);
                pending.Add(new KeyValuePair<string,QuerySection>(cmd,s));
            }
            body=generic||!Labels.ContainsKey(cmd)||cmd=="?"?s:null;
            lastLine=e.Arrival;
            return;
        }
        if(e.Tag!="串口")return;
        if(!generic && (e.Raw.StartsWith("MobiWeave RV")||e.Raw.StartsWith("STOP "))){
            Reset();return;
        }
        string reply=generic?null:Response(e.Raw);
        if(e.Arrival-lastLine>4*System.Diagnostics.Stopwatch.Frequency)pending.Clear();
        if(reply!=null){
            int i=pending.FindIndex(p=>p.Key==reply);
            if(i>=0){
                body=pending[i].Value;
                pending.RemoveRange(0,i+1);
                e.Section=body;
            }else body=Start(e,Labels[reply]);
            lastLine=e.Arrival;
            if(reply=="studio")body=null;
            return;
        }
        // Live asynchronous events are independent of a multi-line console report.
        if(!generic && Event.IsMatch(e.Raw) && (body==null||body.Name!="原版快照"))return;
        if(e.Arrival-lastLine>2*System.Diagnostics.Stopwatch.Frequency)body=null;
        if(body==null && pending.Count>0 && (e.Raw.Contains("命令") || e.Raw.Contains("未响应") || e.Raw.Contains("页码"))){
            body=pending[0].Value;pending.RemoveAt(0);
        }
        e.Section=body;lastLine=e.Arrival;
    }
}
}
