using System;
using System.Text;
using System.Text.RegularExpressions;
using System.Collections.Generic;
using System.Web.Script.Serialization;

namespace MW {
internal class Entry {
    public QuerySection Section {get;set;}
    public bool IsHeader {get;set;}
    public bool HasSection {get{return Section!=null;}}
    public long Order;
    public string Source;
    public readonly long Arrival=System.Diagnostics.Stopwatch.GetTimestamp();
    public string Stamp {get;set;}
    public string Device {get;set;}
    public string Tag {get;set;}
    public string Text {get;set;}
    public string Raw {get;set;}
    public string Hex {get;set;}
    public string Tone {get;set;}
    public string Key {get;set;}
    public Entry(string raw,string tag="串口") {
        Stamp=DateTime.Now.ToString("HH:mm:ss.fff");
        Raw=Text=raw; Tag=tag; Key="";
    }
    public override string ToString(){return Stamp+"  "+Device+"  "+Tag+"  "+Text;}
}
internal class Node {
    public string Version="—", Id="—", State="等待快照", Ble="—", Peers="—", Queue="—", Mail="—", Heap="—", Uptime="—",Boot="—";
    public int Warnings;
    public DateTime Updated=DateTime.MinValue;
    public string Summary {
        get {
            if (Updated==DateTime.MinValue) return State;
            return (Id=="—"?"":Id+" 号 · ")+State+"   "+Version+"   "+Uptime+"   "+Updated.ToString("HH:mm:ss")+" 更新"+
                ((DateTime.Now-Updated).TotalSeconds>30?"（快照已过期）":"");
        }
    }
    static readonly Regex Event=new Regex(@"^(\d+) n=(\d+) ([A-Z_0-9]+) a=(\d+) b=(\d+)(?: key=([A-Fa-f0-9]+/\d+/\d+/\d+))?$",RegexOptions.Compiled);
    static readonly string[] Results={"本机已提交","未配组","未绑定","目标或内容无效","没有发布权限","队列已满","配置中"};
    static string Target(string s){return s=="65535"?"广播":s+" 号";}
    static string[] Split(string s){return Regex.Split(s.Trim(),@"\s+");}
    public void Parse(Entry e) {
        Apply(e);
        if(e.Tag=="异常" || e.Tag=="警告") Warnings++;
    }
    void Apply(Entry e) {
        var s=e.Raw;
        if (s.StartsWith("{\"mw\":1,")) {
            try {
                var j=new JavaScriptSerializer().Deserialize<Dictionary<string,object>>(s);
                int state=Convert.ToInt32(j["state"]);
                int up=Convert.ToInt32(j["up"]);
                string[] fields={"fw","boot","n","ble","sync","bound","peers","q","mail","heap","lost"};
                foreach(string k in fields) if(!j.ContainsKey(k)||j[k]==null) return;
                State=new[]{"未配组","运行中","配置中","启动中止"}[state];
                Boot=j["boot"].ToString(); Version=j["fw"].ToString(); Id=j["n"].ToString();
                Uptime=String.Format("{0:D2}:{1:D2}:{2:D2}",up/3600,up/60%60,up%60);
                Ble=j["ble"]+"/3"; Peers=j["peers"].ToString(); Queue=j["q"]+"/32";
                Mail=j["mail"]+"/32"; Heap=j["heap"]+" KiB"; Updated=DateTime.Now;
                e.Tag=state==3?"异常":j["lost"].ToString()=="0"?"状态":"警告";
                e.Text=Version+" · "+Id+" 号 · "+State+" · 绑定 "+j["bound"]+" · 同步 "+j["sync"]+" · 启动 "+Boot+" · 日志丢失 "+j["lost"];
            } catch(Exception) {e.Tag="警告";e.Text="无法解析快照  "+s;}
            return;
        }
        if (s.StartsWith("MobiWeave RV") || s.StartsWith("---- RV")) {
            var p=Split(s); Version=p[1]; e.Tag="状态";
            if(s.StartsWith("MobiWeave RV")) {Reset(); State="正在启动";}
            return;
        }
        if(s.StartsWith("STOP ")) {Reset(); State="启动中止";e.Tag="异常";e.Text="启动中止，查看故障诊断 · "+s.Substring(5);return;}
        if(s.StartsWith("LOG_LOST ")) {e.Tag="警告";e.Text="板端丢失 "+s.Substring(9)+" 条日志，记录可能不完整";return;}
        if(s.StartsWith("PAIR conn=")){e.Tag="蓝牙";e.Text="配对核对，确认手机数字一致后短按 BOOT · "+s;return;}
        if(s.StartsWith("本机  ")) {
            Reset();
            var p=Split(s);
            if(p.Length>=7 && p[2]=="号"){Id=p[1];State=String.Join(" ",p,6,p.Length-6);} else State=s.Substring(2).Trim();
            e.Tag="状态"; return;
        }
        if(s.StartsWith("运行  ")||s.StartsWith("蓝牙    连接")||s.StartsWith("通信    邻居")||s.StartsWith("设备    NVS")) {
            var p=Split(s);
            if(p[0]=="运行" && p.Length>=4){Uptime=p[1];Boot=p[3];}
            if(p[0]=="蓝牙" && p.Length>=3) Ble=p[2];
            if(p[0]=="通信" && p.Length>=7){Peers=p[2]; Queue=p[4]; Mail=p[6];}
            if(p[0]=="设备" && p.Length>=3) {Heap=p[p.Length-2]+" "+p[p.Length-1];Updated=DateTime.Now;}
            e.Tag=s.Contains("异常")?"异常":"状态";return;
        }
        var m=Event.Match(s);
        if(!m.Success){
            if(s.Contains("失败 [")||s.Contains("启动中止")||s.StartsWith("错误码")||s.Contains("协议任务未响应")) e.Tag="异常";
            return;
        }
        string code=m.Groups[3].Value,a=m.Groups[4].Value,b=m.Groups[5].Value;
        string node=m.Groups[2].Value;
        if(Id!="—" && Id!=node) Reset();
        Id=node; e.Key=m.Groups[6].Value;
        string t=null, kind="状态";
        switch(code) {
        case "BOOT": Reset(); Id=node; Boot=a; State="已启动";t="启动计数 "+a;break;
        case "NODE_BOOT":t="节点 "+a+" · 启动计数 "+b;break;
        case "BLE_UP":kind="蓝牙";t="手机已连接 · 连接 "+a;break;
        case "BLE_DOWN":kind="蓝牙";t="手机已断开 · 连接 "+a;break;
        case "CONN_MTU":kind="蓝牙";t="连接 "+a+" · MTU "+b;break;
        case "CAPABILITY_READ":kind="蓝牙";t="连接 "+a+" 请求读取能力 · V"+b;break;
        case "SUBSCRIBE":kind="蓝牙";t="连接 "+a+(b=="1"?" 已订阅通知":" 已取消订阅");break;
        case "BOND_READY":kind="蓝牙";t="配对就绪 · 连接 "+a;break;
        case "BOUND":kind="蓝牙";t="终端已绑定 · 连接 "+a;break;
        case "SYNC_READY":kind="蓝牙";t="同步状态已推送 · 连接 "+a;break;
        case "MODE_PROMPT":t=(a=="1"?"配置中":"已退出配置")+" · 待确认操作 "+b;break;
        case "PAIR_STATUS":kind=b=="0"?"蓝牙":"警告";t="连接 "+a+" · 配对结果 "+b;break;
        case "BONDS_CLEARED":kind="蓝牙";t="系统配对已清理 · "+a;break;
        case "MANAGER_GRANTED":t="已批准管理权限 · 连接 "+a;break;
        case "ADVERTISING":kind="蓝牙";t="已开启蓝牙广播";break;
        case "SHORT_PRESS_REQUIRED":kind="蓝牙";t="等待短按确认"+(b=="1"?"配对":b=="2"?"登记":"授权");break;
        case "REGISTERED_RETRY_BIND":t="已登记，请重新绑定";break;
        case "SUBMIT_RESULT":int i;kind=b=="0"?"提交":"警告";t=Int32.TryParse(b,out i)&&i<Results.Length?Results[i]:"提交结果 "+b;break;
        case "SOURCE_QUEUE":case "FORWARD_QUEUE":kind="队列";t=(code=="SOURCE_QUEUE"?"本机待发":"中继入队")+" · 目标 "+Target(a)+" · 下一跳 "+Target(b);break;
        case "INBOX_ADD":kind="队列";t="加入本地收件箱 · 编号 "+a;break;
        case "INBOX_REMOVED":kind="队列";t="已移出本地收件箱 · 编号 "+a;break;
        case "UART_DATA_TX":kind="发送";t="写入 LoRa 串口 → "+Target(a)+" · 第 "+b+" 次尝试";break;
        case "DATA_RX":kind="接收";t="接收来自 "+Target(a)+" 的数据 · 第 "+b+" 跳";break;
        case "HOP_CONFIRMED":kind="确认";t=Target(a)+" 已确认本跳"+(b=="1"?" · 对方已有":" · 已接收");break;
        case "UART_ACK_TX":kind="确认";t="向 "+Target(a)+" 写出逐跳确认 · 状态 "+b;break;
        case "PHONE_ITEM":kind="蓝牙";t="推送收件 "+b+" → 本板手机 "+a;break;
        case "PHONE_SAVED":kind="回执";t="本板手机 "+a+" 已返回保存回执 · 收件 "+b;break;
        case "DUPLICATE":kind="接收";t="重复消息，已去重";break;
        case "ROUTE_SWITCH":kind="路由";t="两次超时，切换下一跳 "+Target(a)+" → "+Target(b);break;
        case "ROUTE_CHANGED":case "ROUTE":kind="路由";t="前往 "+Target(a)+" · 下一跳 "+Target(b);break;
        case "NEIGHBOR":kind="路由";t="邻居 "+Target(a)+" · 罚分 "+b;break;
        case "RETRY_TIMEOUT":case "RETRY_BUSY":kind="警告";t=Target(a)+(code=="RETRY_BUSY"?" 忙":" 确认超时")+" · 准备第 "+b+" 次发送";break;
        case "TIMEOUT_LIMIT":case "BUSY_LIMIT":kind="异常";t=Target(a)+(code=="BUSY_LIMIT"?" 持续忙":" 本跳确认超时")+"，已用完 "+b+" 次尝试";break;
        case "NVS_ERROR":kind="异常";t="存储读写异常，请查看诊断，保留现场";break;
        case "BAD_FRAME":case "STREAM_REJECT":kind="警告";t="拒绝无线帧 · "+(a=="3"?"CRC 校验失败":"错误 "+a)+" · "+b+" 字节";break;
        case "QUEUE_MAIL":Queue=a+"/32"; Mail=b+"/32";t="待发 "+a+" · 收件箱 "+b;break;
        case "HEAP_STACK_FREE":t="可用堆 "+a+" 字节 · 栈余量 "+b+" 字节";break;
        case "CONFIG_OPEN":case "CONFIG_CLOSED":case "CONFIG_SAVED":case "CLEARED":
            Reset();t=code=="CONFIG_OPEN"?"已进入配置模式":code=="CONFIG_CLOSED"?"已退出配置模式":code=="CONFIG_SAVED"?"已保存组配置":"组配置已清除";break;
        default:
            if(Faults.ContainsKey(code)){kind="警告";t=Faults[code]+" · "+a+" / "+b;}
            else return;
            break;
        }
        e.Tag=kind; e.Text=node+" 号  "+t+(e.Key==""?"":"    #"+e.Key.Substring(e.Key.IndexOf('/')+1));
    }
    static readonly Dictionary<string,string> Faults=new Dictionary<string,string>{
        {"ADV_RETRY","重试蓝牙广播"},{"UNPAIR_BUSY","清理配对时设备忙"},{"UNPAIR_ERROR","清理配对失败"},{"SEQUENCE_LIMIT","序号耗尽，需要重启"},
        {"TX_EXPIRED","发送过期"},{"RX_EXPIRED","接收已过期"},{"PEER_EXPIRED","对端报告过期"},{"HOP_LIMIT","已达跳数上限"},
        {"FORWARD_FULL","中继队列已满"},{"RX_BUSY","接收端忙"},{"ACK_MISMATCH","确认与待发消息不匹配"},
        {"ACK_QUEUE_FULL","确认队列满"},{"ACK_STALE","确认过期"},{"ID_CONFLICT","消息键冲突"},{"PHONE_PAUSED","手机推送暂停"},
        {"UART_SHORT","串口写入不完整"},{"BOND_FAILED","蓝牙配对失败"},{"AUTH_TIMEOUT","授权超时"},{"BLE_RESET","蓝牙复位"},
        {"REGISTER_FULL","手机登记已满"},{"TIMER_FAILED","计时器启动失败"},{"SECURITY_START_FAIL","启动配对失败"}};
    void Reset(){Updated=DateTime.MinValue;Id=Ble=Peers=Queue=Mail=Heap=Uptime=Boot="—"; State="等待快照";}
}
}
