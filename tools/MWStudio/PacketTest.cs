using System;
using System.IO;
using System.Text;
using System.Linq;
using System.Collections.Generic;
using System.Globalization;

namespace MW {
// Offline single-hop model. Time is virtual, in milliseconds. Packet size only
// contributes to the application byte count. No radio or SerialPort is involved.
internal sealed class TestPlan {
    public string From="A",To="B";
    public int Packets=1000,Rounds=1,Interval=1000,Payload=32,Retries=2,Timeout=2500,Delay=80,Seed=22;
    public double Loss=5,AckLoss=2,Target=95;
    public bool Ack=true;
    public int Total {get{return Packets*Rounds;}}
    public static readonly string[] Boards={"A","B","C","D"};
    public string Route {get{return From+" 板 → "+To+" 板";}}
    public string[] Values(){
        return new[]{From,To,Ack?"1":"0",Packets.ToString(),Rounds.ToString(),Interval.ToString(),Payload.ToString(),
            Loss.ToString(CultureInfo.InvariantCulture),AckLoss.ToString(CultureInfo.InvariantCulture),Retries.ToString(),
            Timeout.ToString(),Delay.ToString(),Seed.ToString(),Target.ToString(CultureInfo.InvariantCulture)};
    }
    static int Whole(string input,string name,int min,int max){
        int n;
        if(!Int32.TryParse(input,out n)||n<min||n>max)
            throw new FormatException(name+"请填 "+min+" 至 "+max+" 的整数");
        return n;
    }
    static double Percent(string input,string name){
        double n;
        if(!Double.TryParse(input.Trim(),NumberStyles.AllowDecimalPoint,CultureInfo.InvariantCulture,out n)||
           Double.IsNaN(n)||n<0||n>100)throw new FormatException(name+"请填 0 至 100 的数字");
        return n;
    }
    public static TestPlan Load(string[] a){
        if(a.Length!=14||!Boards.Contains(a[0])||!Boards.Contains(a[1])||(a[2]!="1"&&a[2]!="0"))
            throw new FormatException("请检查测试参数");
        if(a[0]==a[1])throw new FormatException("请选择不同的发送板和接收板");
        var p=new TestPlan{From=a[0],To=a[1],Ack=a[2]=="1",
            Packets=Whole(a[3],"每轮包数",1,100000),Rounds=Whole(a[4],"轮数",1,100),
            Interval=Whole(a[5],"发包间隔",0,600000),Payload=Whole(a[6],"载荷字节数",1,108),
            Loss=Percent(a[7],"数据丢失率"),Delay=Whole(a[11],"单程时延",1,30000),
            Seed=Whole(a[12],"随机种子",0,Int32.MaxValue),Target=Percent(a[13],"合格线")};
        if(p.Total>200000)throw new FormatException("每轮包数乘以轮数不能超过 200000");
        if(p.Ack){
            p.AckLoss=Percent(a[8],"确认丢失率");p.Retries=Whole(a[9],"重试上限",0,10);
            p.Timeout=Whole(a[10],"确认超时",2,600000);
            if(p.Timeout<2*p.Delay)throw new FormatException("确认超时至少为单程时延的两倍，当前模型不处理迟到确认");
        }
        return p;
    }
}

internal struct Packet {
    public int Index,Round,Number,Tries,Received;
    public long Start,End;
    public bool Confirmed;
    public int Type(bool ack){
        if(Received==0)return 3;
        if(ack&&!Confirmed)return 2;
        return Tries>1?1:0;
    }
    public string Result(bool ack){
        return new[]{"已收","重试后确认","已收未确认","未收到"}[Type(ack)];
    }
}

internal sealed class PacketStats {
    public int Sent,Attempts,Received,Unique,Confirmed;
    public int Missing {get{return Sent-Unique;}}
    public int Duplicates {get{return Received-Unique;}}
    public int Extra {get{return Attempts-Sent;}}
    public double Pdr {get{return Sent==0?0:100.0*Unique/Sent;}}
    public void Add(Packet row){
        Sent++;Attempts+=row.Tries;Received+=row.Received;
        if(row.Received>0)Unique++;
        if(row.Confirmed)Confirmed++;
    }
}
internal sealed class PacketRun {
    public readonly TestPlan Plan;
    public readonly PacketStats Total=new PacketStats();
    public readonly PacketStats[] Rounds;
    public readonly List<Packet> Data;
    readonly Random random;
    long next;
    public bool Done {get{return Total.Sent==Plan.Total;}}
    public long Elapsed {get{return Data.Count==0?0:Data[Data.Count-1].End;}}
    public string Outcome {get{return !Done?"未完成":Total.Pdr>=Plan.Target?"达标":"未达标";}}
    public PacketRun(TestPlan plan){
        Plan=plan;random=new Random(plan.Seed);
        Rounds=Enumerable.Range(0,plan.Rounds).Select(i=>new PacketStats()).ToArray();
        Data=new List<Packet>(plan.Total);
    }
    public Packet Step(){
        if(Done)throw new InvalidOperationException("本次模拟已完成");
        var p=Plan;
        var r=new Packet{Index=Total.Sent+1,Round=Total.Sent/p.Packets+1,
            Number=Total.Sent%p.Packets+1,Start=next,End=next};
        for(int attempt=0;attempt<=(p.Ack?p.Retries:0);attempt++){
            r.Tries++;
            bool arrives=random.NextDouble()*100>=p.Loss;
            if(arrives)r.Received++;
            if(!p.Ack){r.End+=p.Delay;break;}
            if(arrives&&random.NextDouble()*100>=p.AckLoss){
                r.Confirmed=true;r.End+=2*p.Delay;break;
            }
            r.End+=p.Timeout;
            if(attempt<p.Retries)r.End+=random.Next(200,1201);
        }
        // A stop-and-wait sender cannot start a new packet while waiting for an ACK.
        next=p.Ack?Math.Max(r.Start+p.Interval,r.End):r.Start+p.Interval;
        Total.Add(r);Rounds[r.Round-1].Add(r);Data.Add(r);
        return r;
    }
    public void Export(string path){
        var p=Plan;
        using(var output=new StreamWriter(path,false,new UTF8Encoding(true))){
            output.WriteLine("电脑模拟,非实板测量,发送板,接收板,确认模式,每轮包数,轮数,间隔ms,载荷字节,数据丢失%,确认丢失%,重试上限,超时ms,单程ms,随机种子,合格线%");
            var a=p.Values();
            a[2]=p.Ack?"逐跳确认":"单发";
            if(!p.Ack)a[8]=a[9]=a[10]="";
            output.WriteLine("离线模拟,"+Outcome+","+String.Join(",",a));
            output.WriteLine("范围,源包数,发送尝试,接收总数,唯一接收,缺失,重复,重发,已确认,唯一收包率%,每次尝试收包率%");
            WriteStats(output,"合计",Total);
            for(int i=0;i<Rounds.Length;i++)if(Rounds[i].Sent>0)WriteStats(output,"第 "+(i+1)+" 轮",Rounds[i]);
            output.WriteLine("序号,轮次,轮内序号,发起ms,结束ms,尝试次数,接收次数,重复次数,收到确认,结果");
            foreach(var r in Data)
                output.WriteLine(String.Join(",",r.Index,r.Round,r.Number,r.Start,r.End,r.Tries,r.Received,
                    Math.Max(0,r.Received-1),p.Ack?(r.Confirmed?"是":"否"):"不适用",r.Result(p.Ack)));
        }
    }
    void WriteStats(StreamWriter o,string scope,PacketStats s){
        o.WriteLine(String.Join(",",scope,s.Sent,s.Attempts,s.Received,s.Unique,s.Missing,s.Duplicates,s.Extra,
            Plan.Ack?s.Confirmed.ToString():"",s.Pdr.ToString("F4",CultureInfo.InvariantCulture),
            (s.Attempts>0?100.0*s.Received/s.Attempts:0).ToString("F4",CultureInfo.InvariantCulture)));
    }
}
}
