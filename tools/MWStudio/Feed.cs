using System;
using System.IO;
using System.Linq;
using System.Threading;
using System.Text;
using System.Collections.Generic;
using System.Windows;
using System.Windows.Media;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Input;

namespace MW {
internal partial class Studio {
    void Tick(){
        ++cycle;
        if(cycle%16==0 && devices.Any(d=>d.Demo))Sample();
        var batchEntries=new List<KeyValuePair<Device,Entry>>();
        foreach(var d in devices){
            if(d.Polling && d.Connected && DateTime.UtcNow>=d.NextPoll){
                d.NextPoll=DateTime.UtcNow.AddSeconds(5);
                try{d.Send(Device.Encode(d.Info.Version=="RV2.2"?"studio":"status",1));}
                catch(InvalidOperationException ex){Info(ex.Message);}
            }
            Entry e;int remaining=180;
            while(remaining-->0 && d.Take(out e))batchEntries.Add(new KeyValuePair<Device,Entry>(d,e));
        }
        bool rebuild=false;
        foreach(var pair in batchEntries.OrderBy(p=>p.Value.Arrival)){
            var d=pair.Key;
            Store(d,pair.Value);
            if(recent&&pair.Value.IsHeader)rebuild=true;
            if(!paused && !rebuild && (current==null || current==d))Append(d,pair.Value);
        }
        foreach(var d in devices)
            if(d.History.Count>2400)d.History.RemoveRange(0,d.History.Count-2000);
        if(!paused && rebuild)Refresh();
        else if(batchEntries.Count>0 && !paused)Finish();
        if(batchEntries.Count>0 || cycle%8==0) Update();
        if(Box("Target").Items.OfType<Device>().Any(x=>x.Done))Sidebar();
    }
    void Store(Device d,Entry e){
        e.Order=++seq;e.Device=d.Name;e.Source=d.Demo?"模拟":d.Import?"导入":d.Port;
        if(!d.Demo || d.History.Count!=0 || !e.Raw.StartsWith("{\"mw\":"))d.Sections.Track(e,d.Generic);
        if(e.Tag=="串口" && !d.Generic)d.Info.Parse(e);
        else if(e.Tag=="异常")d.Info.Warnings++;
        d.History.Add(e);
        if(e.Tag=="异常")Info(d.Name+" · "+e.Text);
    }
    bool Match(Entry e){
        if(recent&&(e.Section==null||!e.Section.Latest))return false;
        string take=Field("Search").Text;
        if(take.Length>0 && ((e.Section==null?"":e.Section.Caption)+"\n"+e.Raw+"\n"+e.Text+"\n"+e.Device+"\n"+e.Tag+"\n"+(mode==3?e.Hex:"")).IndexOf(take,StringComparison.OrdinalIgnoreCase)<0)return false;
        switch(Box("Filter").SelectedIndex){
            case 1:return e.Tag=="警告"||e.Tag=="异常";
            case 2:return "发送 接收 确认 提交".Contains(e.Tag);
            case 3:return e.Tag=="蓝牙"||e.Tag=="回执";
            case 4:return e.Tag=="路由"||e.Tag=="队列";
            case 5:return "状态 记录 串口".Contains(e.Tag);
            case 6:return e.Tag=="指令";
            default:return true;
        }
    }
    string Tone(string tag){
        if(tag=="警告")return "Warn";
        if(tag=="异常")return "Error";
        if("接收 确认 回执".Contains(tag))return "Accent";
        if("路由 蓝牙".Contains(tag))return "Violet";
        if("发送 提交 指令".Contains(tag))return "Blue";
        return "Sub";
    }
    void Append(Device d,Entry e){
        if(!Match(e))return;
        int i=split?devices.IndexOf(d):0;
        var list=panes[i];
        string text=mode==1?e.Raw:mode==2&&e.Text!=e.Raw?e.Text+"\n"+e.Raw:mode==3&&!String.IsNullOrEmpty(e.Hex)?e.Hex:e.Text;
        var shown=new Entry(e.Raw,e.Tag){Section=e.Section,IsHeader=e.IsHeader,Text=text,Device=split?"":e.Device,Stamp=e.Stamp,Key=e.Key,Tone=ColorOf(Tone(e.Tag)).ToString()};
        list.Items.Add(shown);
    }
    void Finish(){
        foreach(var list in panes){
            if(list.Items.Count>1200){
                var tail=list.Items.Cast<Entry>().Skip(list.Items.Count-1000).ToArray();
                list.Items.Clear();
                foreach(var item in tail)list.Items.Add(item);
            }
            if(list.Items.Count>0&&!paused)list.ScrollIntoView(list.Items[list.Items.Count-1]);
        }
        bool none=devices.Count==0;
        Get<StackPanel>("Empty").Visibility=Visible(panes.All(x=>x.Items.Count==0)&&(!split||none));
        Txt("EmptyTitle").Text=none?"连接你的第一台设备":"暂无匹配的日志";
        Txt("Hint").Text=none?"连接串口开始记录，或打开已有日志进行查看":recent?"发送一条查询，或点击「显示全部」返回事件流":"等待串口数据，或尝试更改筛选条件";
        Btn("Try").Visibility=Visible(none);
    }
    bool recent;
    void Refresh(){
        Btn("Recent").Content=recent?"显示全部":"仅看最新";
        Btn("Recent").Foreground=ColorOf(recent?"Accent":"Sub");
        Btn("Recent").Background=ColorOf(recent?"Select":"Field");
        for(int i=0;i<modes.Count;i++){
            modes[i].Background=i==mode?ColorOf("Select"):Brushes.Transparent;
            modes[i].Foreground=ColorOf(i==mode?"Accent":"Sub");
        }
        var grid=Get<UniformGrid>("Panes");grid.Children.Clear();panes.Clear();
        if(devices.Count<2)split=false;
        grid.Columns=split?2:1;
        int n=split?devices.Count:1;
        for(int i=0;i<n;i++){
            DockPanel panel=new DockPanel();
            if(split){
                var title=new TextBlock{Text="  "+devices[i].Name+"   ·   "+devices[i].Label,Foreground=ColorOf("Accent"),FontSize=12,Margin=new Thickness(6,5,6,5)};
                DockPanel.SetDock(title,Dock.Top);panel.Children.Add(title);
            }
            var box=new ListBox{ItemTemplate=(DataTemplate)w.Resources["LogRow"],Background=Brushes.Transparent,BorderThickness=new Thickness(0),SelectionMode=SelectionMode.Extended,FontSize=14};
            VirtualizingPanel.SetIsVirtualizing(box,true);
            VirtualizingPanel.SetVirtualizationMode(box,VirtualizationMode.Recycling);
            ScrollViewer.SetHorizontalScrollBarVisibility(box,ScrollBarVisibility.Disabled);
            box.MouseDoubleClick+=delegate{
                var selected=box.SelectedItem as Entry;
                if(selected!=null && !String.IsNullOrEmpty(selected.Key)) Field("Search").Text=selected.Key;
            };
            box.PreviewKeyDown+=delegate(object o,KeyEventArgs k){
                if(k.Key==Key.C&&Keyboard.Modifiers==ModifierKeys.Control){k.Handled=true;Copy(box,false);}
            };
            var menu=new ContextMenu();
            var copy=new MenuItem{Header="复制所选行    Ctrl+C"};
            copy.Click+=delegate{Copy(box,false);};menu.Items.Add(copy);
            var raw=new MenuItem{Header="复制原始文本"};raw.Click+=delegate{Copy(box,true);};menu.Items.Add(raw);
            var trace=new MenuItem{Header="按完整消息键筛选"};
            trace.Click+=delegate{Entry e=box.SelectedItem as Entry;if(e!=null)Field("Search").Text=e.Key;};menu.Items.Add(trace);
            box.ContextMenu=menu;
            panel.Children.Add(box);panes.Add(box);
            grid.Children.Add(new Border{Child=panel,BorderThickness=split?new Thickness(1):new Thickness(0),BorderBrush=ColorOf("Line"),CornerRadius=new CornerRadius(5)});
        }
        var history=Selected().SelectMany(d=>d.History.Select(e=>new {Device=d,Event=e})).OrderBy(x=>x.Event.Order);
        foreach(var pair in history)Append(pair.Device,pair.Event);
        Finish();Update();
    }
    void Copy(ListBox box,bool raw){
        if(box.SelectedItems.Count>0)Guard(()=>Clipboard.SetText(String.Join(Environment.NewLine,box.SelectedItems.Cast<Entry>().Select(x=>raw?x.Raw:x.ToString()))));
    }
    void Submit(string s,bool quick){
        if(String.IsNullOrEmpty(s))return;
        if(quick&&devices.Any(d=>d.Demo)){
            DemoQuery(current??devices.First(),s);
            return;
        }
        var choice=Box("Target").SelectedItem;
        var targets=devices.Where(d=>d.Connected&&(d==choice||choice as string=="全部实串口")).ToList();
        if(targets.Count==0){Info("请先连接目标串口");return;}
        if(quick&&targets.Any(d=>d.Generic)){Info("通用设备请使用手动发送");return;}
        if(targets.Count>1 && MessageBox.Show(w,"将向 "+targets.Count+" 个串口同时发送，是否继续？","多设备发送",MessageBoxButton.YesNo,MessageBoxImage.Question)!=MessageBoxResult.Yes)return;
        byte[] data=Device.Encode(s,quick?1:Box("Ending").SelectedIndex);
        foreach(var d in targets)d.Send(data);
        if(!quick){Field("Input").Clear();Field("Input").Focus();}
    }
    void Remove(Device d){
        if(d.Demo){Demo();return;}
        d.Closing=true;
        if(!d.Join(1200)){Info("正在关闭串口，请稍后再移除");return;}
        devices.Remove(d);
        if(d==current)current=null;
        Sidebar();Refresh();
        Info("设备已移除，原始文件保留");
    }
    // Preview query grouping without connecting to a serial port.
    void DemoQuery(Device d,string command){
        int id=devices.IndexOf(d)+1;
        int peer=id==1?2:1;
        string title,body;
        int mail=Math.Min(32,batch);
        switch(command){
            case "status":
                title="节点状态";
                body="本机    "+id+" 号 · "+(id==1?"队长":"队员")+" · 运行中\n运行    00:00:23  启动计数 7\n蓝牙    连接 1/3  已绑定 1  已同步 1  暂停 0\n通信    邻居 1  待发 0/32  收件箱 "+mail+"/32\n设备    NVS 通过  LoRa 串口已启用  空闲堆 182 KiB";
                break;
            case "neighbors":title="直连邻居 · 1 条";body="节点    上次听到    罚分    单播状态\n"+peer+"       1 秒前       0       可选";break;
            case "routes":title="路由表 · 1 条";body="目标    下一跳    估计跳数    方式\n"+peer+"         "+peer+"              1       直达";break;
            case "queue":title="待发数据 · 0 条";body="待发 0/32  待回 ACK 0  收件箱 "+mail+"/32\n没有待发数据。";break;
            case "stats":title="本次启动统计";body=id==1?"串口发出 "+(batch+batch/4)+"    其中重发 "+batch/4+"\n本跳确认 "+batch:"接纳新包 "+batch+"\n保存回执 "+batch;break;
            case "diag":title="只读诊断";body="启动      完成  复位原因：上电\n容量      Flash 16 MB  PSRAM 8 MB\nNVS       配置和启动计数校验通过\n日志丢失  0 条";break;
            case "links":title="单播链路";body="节点 "+peer+"  确认 "+(id==1?batch:0)+" / 尝试 "+(id==1?batch+batch/4:0)+"  罚分 0";break;
            case "changes":title="重试换路记录";body="本页暂无记录。";break;
            case "studio":title=null;body=DemoSnapshot(id);break;
            default:title="串口命令";body="status   节点状态     stats   收发统计\nneighbors   直连邻居     routes   路由表\nqueue    待发队列     diag    故障诊断";break;
        }
        Store(d,new Entry(command,"指令"));
        if(title!=null)Store(d,new Entry("---- RV2.2  "+title+" ----"));
        foreach(string line in body.Split('\n'))Store(d,new Entry(line));
        if(!paused)Refresh();
        Info(d.Name+" · 模拟查询，没有写入串口"+(paused?" · 显示已暂停":""));
    }
    string DemoSnapshot(int id){
        return "{\"mw\":1,\"fw\":\"RV2.2\",\"n\":"+id+",\"boot\":7,\"up\":23,\"state\":1,\"ble\":1,\"bound\":1,\"sync\":1,\"peers\":1,\"q\":0,\"mail\":"+Math.Min(32,batch)+",\"heap\":182,\"lost\":0}";
    }
    int batch;
    void Sample(){
        var demo=devices.Where(x=>x.Demo).ToArray();
        if(demo.Length!=2)return;
        ++batch;
        string key=" key=0102030405060708/1/7/"+batch;
        string time=(23500+batch*2000).ToString();
        Action<int,string> emit=(i,line)=>demo[i].Post(new Entry(time+" n="+(i+1)+" "+line+key));
        emit(0,"SUBMIT_RESULT a=1 b=0");emit(0,"UART_DATA_TX a=2 b=1");
        if(batch%4==0){emit(0,"RETRY_TIMEOUT a=2 b=2");emit(0,"UART_DATA_TX a=2 b=2");}
        emit(1,"DATA_RX a=1 b=1");emit(1,"INBOX_ADD a="+batch+" b=6");
        emit(1,"UART_ACK_TX a=1 b=0");emit(0,"HOP_CONFIRMED a=2 b=0");
        emit(1,"PHONE_ITEM a=1 b="+batch);emit(1,"PHONE_SAVED a=1 b="+batch);
        // Cross-port receive order is the host's observation, not a common board clock.
    }
    void Demo(){
        recent=false;
        if(devices.Any(d=>d.Demo)){
            devices.RemoveAll(x=>x.Demo); current=null;
            Info("已退出模拟演示");Sidebar();Refresh();return;
        }
        if(devices.Count>0){Info("为避免混入真实记录，请先移除设备和历史文件再演示");return;}
        batch=0;paused=false;Btn("Pause").Content="暂停";
        for(int i=1;i<=2;i++){
            var d=new Device{Name=i==1?"队长板":"队员板",Demo=true};devices.Add(d);
            Store(d,new Entry(DemoSnapshot(i)));
        }
        Info("模拟数据   ·   不连接串口，不写入实测日志   ·   双击事件按消息键筛选");
        Field("Search").Clear();Box("Filter").SelectedIndex=0;
        Sidebar();Refresh();Sample();Tick();
    }
}
}
