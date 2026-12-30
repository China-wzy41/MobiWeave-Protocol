using System;
using System.IO;
using System.Linq;
using System.Text;
using System.Windows;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Controls;
using System.Reflection;
using System.Windows.Threading;

[assembly:AssemblyTitle("MW S1.1")]
[assembly:AssemblyVersion("1.1.0.0")]
[assembly:AssemblyProduct("MW S1.1")]
[assembly:AssemblyDescription("织网串口调试台")]
namespace MW {
internal partial class Studio {
    void Check(bool success,string title){
        if(!success)throw new Exception(title);
        File.AppendAllText("test-result.txt","PASS  "+title+Environment.NewLine);
    }
    void Shot(string path,int width=1180,int height=744,Window target=null){
        var window=target??w;
        var content=(FrameworkElement)window.Content;
        window.Width=width;window.Height=height;
        window.UpdateLayout();
        w.Dispatcher.Invoke(DispatcherPriority.ApplicationIdle,new Action(delegate{}));
        content.UpdateLayout();
        var image=new RenderTargetBitmap((int)content.ActualWidth,(int)content.ActualHeight,96,96,PixelFormats.Pbgra32);
        var bg=new DrawingVisual();
        using(var dc=bg.RenderOpen()){dc.DrawRectangle(w.Background,null,new Rect(0,0,content.ActualWidth,content.ActualHeight));}
        image.Render(bg);image.Render(content);
        var encoder=new PngBitmapEncoder();
        encoder.Frames.Add(BitmapFrame.Create(image));
        using(var file=File.Create(path))encoder.Save(file);
    }
    void Test(){
        File.WriteAllText("test-result.txt","");
        w.ShowInTaskbar=false;w.ShowActivated=false;w.Opacity=0;w.Show();
        Shot("empty.png");
        bool dialogSeen=false;
        w.Dispatcher.BeginInvoke(DispatcherPriority.ApplicationIdle,new Action(delegate{
            foreach(Window win in w.OwnedWindows){
                if(win.Title=="连接串口"){dialogSeen=true;win.Close();break;}
            }
        }));
        Connect();
        Check(dialogSeen,"连接对话框与串口枚举");
        Demo();
        Check(panes[0].Items.Count==10&&devices[0].Info.Heap=="182 KiB","演示与 RV2.2 快照");
        Shot("demo.png");
        split=true;Refresh();Check(panes.Count==2&&panes[1].Items.Count==6,"双设备分屏");
        Shot("split.png",1000,650);
        Field("Search").Text="0102030405060708/1/7/1";
        Check(panes.Sum(b=>b.Items.Count)==8,"完整消息键筛选");
        Field("Search").Clear();
        paused=true;Sample();Tick();Check(panes[1].Items.Count==6&&devices[1].History.Count==11,"暂停显示继续采集");
        paused=false;Refresh();
        dark=false;Palette();Sidebar();Refresh();Shot("light.png");
        SimCheck();
        Demo();
        var d=new Device{Name="test"};
        var reader=new Framer(d.Post);
        var text="运行    00:01:02  启动计数 7\r\n蓝牙    连接 1/3  已绑定 1  已同步 1  暂停 0\n通信    邻居 1  待发 2/32  收件箱 3/32\r设备    NVS 通过  LoRa 串口已启用  空闲堆 182 KiB\n";
        foreach(var b in Encoding.UTF8.GetBytes(text))reader.Feed(new[]{b},1);
        Entry e;while(d.Take(out e))Store(d,e);
        Check(d.History.Count==4&&d.Info.Heap=="182 KiB"&&d.Info.Queue=="2/32"&&d.Info.Ble=="1/3","逐字节 UTF-8 与 RV2.1 状态");
        Store(d,new Entry("5 n=2 HOP_CONFIRMED a=3 b=0 key=1234567812345678/2/25/17"));
        Check(d.History.Last().Text.Contains("本跳")&&!d.History.Last().Text.Contains("送达"),"本跳确认语义");
        Store(d,new Entry("9 n=2 FUTURE a=0 b=0"));
        Check(d.History.Last().Text==d.History.Last().Raw,"未知事件保留原文");
        Check(Device.Encode("0a 00 FF",4).SequenceEqual(new byte[]{10,0,255})&&Device.Encode("测",0).Length==5,"HEX、中文与行尾");
        var logfile=Path.GetFullPath("sample.txt");File.WriteAllText(logfile,text,new UTF8Encoding(false));
        d=new Device{Import=true,FilePath=logfile,Name="test"};d.Start();
        Check(d.Join(3000)&&d.Bytes==Encoding.UTF8.GetByteCount(text),"后台文件读取");
        string rawName;
        using(var r=new Recorder(Environment.CurrentDirectory,"SIM","模拟输入")){
            rawName=r.PathName;
            r.Receive(new byte[]{0,255,13},3);
            r.Log("发送",1,"40");
            r.Log("标记",0,"模拟测试");
            r.Receive(new byte[]{10,50},2);
        }
        Check(File.ReadAllBytes(rawName).SequenceEqual(new byte[]{0,255,13,10,50})&&File.ReadAllText(Path.ChangeExtension(rawName,".tsv")).Contains("模拟测试"),"原始字节与索引隔离");
        Check(Cell(" =5").StartsWith("\"'"),"导出转义");
        var fixture=Path.GetFullPath("firmware-sample.txt");
        if(File.Exists(fixture)){
            var board=new Node();
            string packet=File.ReadLines(fixture).First(x=>x.StartsWith("{\"mw\":"));
            board.Parse(new Entry(packet));
            Check(board.Version=="RV2.2"&&board.Heap=="182 KiB"&&board.Id=="1"&&board.Queue=="2/32","直接解析 RV2.2 主机测试输出");
        }
        for(int i=0;i<4;i++)devices.Add(new Device{Import=true,Name="模拟 "+i});
        split=true;dark=true;Palette();Sidebar();Refresh();
        for(int i=0;i<20;i++){
            foreach(var port in devices)for(int j=0;j<150;j++)port.Post(new Entry("112 n=2 UART_DATA_TX a=1 b=1 key=1234567812345678/2/25/"+(1+j+i*150)));
            Tick();
        }
        Check(panes.Count==4&&devices.All(x=>x.History.Count<=2400&&x.Skipped==0&&x.Inbox.IsEmpty)&&panes.All(x=>x.Items.Count<=1200&&x.Items.Count>=1000),"四路模拟共 12000 行，缓存有界");
        Shot("quad.png");
        w.Close();
    }
}
}
