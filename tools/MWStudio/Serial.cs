using System;
using System.IO;
using System.IO.Ports;
using System.Threading;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Text;
using System.Linq;
using System.Globalization;

namespace MW {
// Frame on byte boundaries, including CR/LF in the HEX representation.
// UTF-8 may span any number of reads. The exact stream also goes to disk.
internal class Framer {
    List<byte> buf=new List<byte>();
    readonly Action<Entry> accept;
    public Framer(Action<Entry> action){accept=action;}
    public void Feed(byte[] bytes,int count){
        for(int i=0;i<count;i++){
            byte v=bytes[i];
            if(buf.Count>0 && buf[buf.Count-1]==13 && v!=10) Flush();
            buf.Add(v);
            if(v==10 || buf.Count>=4096) Flush();
        }
    }
    public void Flush() {
        if(buf.Count==0)return;
        var data=buf.ToArray();buf.Clear();
        var s=Encoding.UTF8.GetString(data).TrimEnd('\r','\n').Replace("\0","␀");
        accept(new Entry(s){Hex=BitConverter.ToString(data).Replace('-',' ')});
    }
}
internal sealed class Recorder : IDisposable {
    readonly FileStream raw;
    readonly StreamWriter journal;
    public readonly string PathName;
    public Recorder(string folder,string port,string description) {
        string prefix=Path.Combine(folder,DateTime.Now.ToString("yyyyMMdd_HHmmss_fff")+"_"+port+"_"+Guid.NewGuid().ToString("N").Substring(0,6));
        PathName=prefix+".txt";
        raw=new FileStream(PathName,FileMode.CreateNew,FileAccess.Write,FileShare.Read);
        try{
            journal=new StreamWriter(prefix+".tsv",false,new UTF8Encoding(true));
            journal.AutoFlush=true;
            journal.WriteLine("电脑时间\t方向\t偏移\t字节数\t发送HEX或标记");
            Log("连接",0,port+" "+description);
        }catch{Dispose();throw;}
    }
    public void Log(string kind,int length,string text){
        journal.WriteLine(DateTime.Now.ToString("O")+"\t"+kind+"\t"+raw.Position+"\t"+length+"\t"+text);
    }
    public void Receive(byte[] buf,int n){
        long pos=raw.Position;
        raw.Write(buf,0,n);raw.Flush();
        journal.WriteLine(DateTime.Now.ToString("O")+"\t接收\t"+pos+"\t"+n);
    }
    public void Dispose(){try{if(journal!=null)journal.Dispose();}finally{raw.Dispose();}}
}
internal class Device {
    public string Port, Name, FilePath, Folder;
    public int Baud=115200, Bits=8;
    public StopBits Stop=StopBits.One;
    public Parity ParityMode=Parity.None;
    public bool Generic,Demo,Import,Polling;
    public DateTime NextPoll;
    readonly ConcurrentQueue<string> markers=new ConcurrentQueue<string>();
    public volatile bool Connected,Closing,Done;
    public long Bytes,Skipped;
    public Node Info=new Node();
    public readonly Sections Sections=new Sections();
    public readonly ConcurrentQueue<Entry> Inbox=new ConcurrentQueue<Entry>();
    public List<Entry> History=new List<Entry>();
    readonly ConcurrentQueue<byte[]> pending=new ConcurrentQueue<byte[]>();
    Thread thread;
    int count;
    public override string ToString(){return Name;}
    public string Label {get{return Demo?"模拟数据":Import?"历史文件":Port+"  ·  "+Baud;}}
    public void Post(Entry e){
        if(Interlocked.Increment(ref count)>3500){
            Interlocked.Decrement(ref count);
            Interlocked.Increment(ref Skipped);
            return;
        }
        e.Device=Name;Inbox.Enqueue(e);
    }
    public bool Take(out Entry e){
        if(!Inbox.TryDequeue(out e))return false;
        Interlocked.Decrement(ref count);return true;
    }
    public void Start(){
        thread=new Thread(Read){IsBackground=true};thread.Start();
    }
    public bool Join(int ms){return thread==null||thread.Join(ms);}
    public static byte[] Encode(string text,int ending){
        if(ending<4)return Encoding.UTF8.GetBytes(text+new[]{"\r\n","\n","\r",""}[ending]);
        var s=String.Concat(text.Where(c=>!Char.IsWhiteSpace(c)));
        if(s.Length%2!=0 || s.Length==0)throw new FormatException("请输入完整的十六进制字节，例如 01 FF 0A。");
        var data=new byte[s.Length/2];
        for(int i=0;i<data.Length;i++)data[i]=Byte.Parse(s.Substring(2*i,2),NumberStyles.HexNumber);
        return data;
    }
    public void Send(byte[] bytes) {
        if(!Connected||Closing)throw new InvalidOperationException("请先连接目标串口。");
        if(pending.Count>=16)throw new InvalidOperationException("发送队列已满，请稍后再试。");
        pending.Enqueue(bytes);
    }
    public void Mark(string s){markers.Enqueue(s);Post(new Entry(s,"标记"));}
    void SaveMarkers(Recorder recorder){
        string marker;
        while(markers.TryDequeue(out marker))recorder.Log("标记",0,"'"+marker.Replace('\t',' '));
    }
    void Read(){
        var frame=new Framer(Post);
        try{
            if(Import){
                using(var input=File.Open(FilePath,FileMode.Open,FileAccess.Read,FileShare.ReadWrite)){
                    byte[] buf=new byte[4096];int n;
                    while(!Closing&&(n=input.Read(buf,0,1024))>0){
                        while(!Closing && Volatile.Read(ref count)>1200)Thread.Sleep(20);
                        Interlocked.Add(ref Bytes,n);frame.Feed(buf,n);
                    }
                }
                frame.Flush();
                Post(new Entry("历史文件读取结束，时间列为导入时刻","记录"));
                return;
            }
            Directory.CreateDirectory(Folder);
            using(var port=new SerialPort(Port,Baud,ParityMode,Bits,Stop)){
                port.DtrEnable=false;port.RtsEnable=false;port.ReadTimeout=80;port.WriteTimeout=500;
                port.ReadBufferSize=65536;
                port.Open();
                using(var recorder=new Recorder(Folder,Port,Baud+" "+Bits+" "+ParityMode+" "+Stop+" "+Name)){
                    FilePath=recorder.PathName;
                    Connected=true;
                    Post(new Entry("已连接 "+Port+"，正在保存原始数据","记录"));
                    byte[] buf=new byte[8192];DateTime last=DateTime.UtcNow;
                    while(!Closing){
                        SaveMarkers(recorder);
                        byte[] tx;
                        if(pending.TryDequeue(out tx)){
                            port.Write(tx,0,tx.Length);
                            string hex=BitConverter.ToString(tx).Replace('-',' ');
                            recorder.Log("发送",tx.Length,hex);
                            Post(new Entry(Encoding.UTF8.GetString(tx).TrimEnd('\r','\n').Replace("\0","␀"),"指令"){Hex=hex});
                        }
                        int n;
                        try{n=port.Read(buf,0,buf.Length);}
                        catch(TimeoutException){
                            if((DateTime.UtcNow-last).TotalMilliseconds>=450)frame.Flush();
                            continue;
                        }
                        if(n==0)throw new IOException("串口已断开。");
                        last=DateTime.UtcNow;
                        recorder.Receive(buf,n);
                        Interlocked.Add(ref Bytes,n);
                        frame.Feed(buf,n);
                    }
                    SaveMarkers(recorder);
                    frame.Flush();
                }
            }
        }catch(Exception ex){
            if(!Closing)Post(new Entry((Import?"读取失败":ex is UnauthorizedAccessException?"串口被占用或无权限，请关闭其他监视器并检查日志目录":"采集停止")+" · "+ex.Message,"异常"));
        }finally{
            Connected=false;frame.Flush();
            if(!Import)Post(new Entry("串口已关闭","记录"));
            Done=true;
        }
    }
}
}
