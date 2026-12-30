using System;
using System.IO;
using System.IO.Ports;
using System.Text;
using System.Linq;
using System.Collections.Generic;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Markup;
using System.Windows.Threading;
using System.Windows.Input;
using System.Windows.Media.Imaging;
using System.Reflection;
using System.Diagnostics;
using System.Threading;
using Microsoft.Win32;

namespace MW {
internal partial class Studio {
    Window w;
    T Get<T>(string n) where T:FrameworkElement {return (T)w.FindName(n);}
    Button Btn(string n){return Get<Button>(n);}
    TextBlock Txt(string n){return Get<TextBlock>(n);}
    ComboBox Box(string n){return Get<ComboBox>(n);}
    TextBox Field(string n){return Get<TextBox>(n);}
    public static readonly string Config=Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),"MobiWeave","Studio");
    string folder=Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.MyDocuments),"MobiWeave","SerialLogs");
    readonly List<Device> devices=new List<Device>();
    Device current;
    bool dark=true,paused,split;
    int mode,cycle;
    long seq;
    readonly DispatcherTimer timer=new DispatcherTimer{Interval=TimeSpan.FromMilliseconds(120)};
    readonly List<TextBlock> metrics=new List<TextBlock>();
    readonly List<ListBox> panes=new List<ListBox>();
    readonly Dictionary<Device,TextBlock> deviceLabels=new Dictionary<Device,TextBlock>();
    readonly List<Button> modes=new List<Button>();
    readonly string[] names={"中文","原文","对照","HEX"};
    string setting {get{return Path.Combine(Config,"settings.txt");}}
    Brush ColorOf(string key){return (Brush)w.Resources[key];}
    static SolidColorBrush BrushOf(string hex){return (SolidColorBrush)new BrushConverter().ConvertFromString(hex);}
    void Palette(){
        string[] keys={"Base","Panel","Field","Line","Ink","Sub","Accent","OnAccent","Select","Blue","Warn","Error","Violet"};
        string[] values=(dark?"#0D121B #141C28 #1D2939 #293649 #E6EDF6 #99ABC1 #52DEBE #092420 #19393B #74B3FF #F4BD64 #FF8589 #B6A3FF":
            "#EEF3F7 #FFFFFF #F2F6FA #DDE5EE #162439 #5A6C83 #007C69 #FFFFFF #DCF4EF #2367BE #9E5900 #C73348 #6948C1").Split(' ');
        for(int i=0;i<keys.Length;i++) w.Resources[keys[i]]=BrushOf(values[i]);
        Btn("Theme").Content=dark?"浅色":"深色";
    }
    void Save(){
        try{Directory.CreateDirectory(Config);File.WriteAllLines(setting,new[]{folder,dark?"dark":"light"});}
        catch(Exception ex){Info("偏好未保存 · "+ex.Message);}
    }
    void Info(string msg){Txt("Notice").Text=msg;Txt("Notice").ToolTip=msg;}
    void Guard(Action action){
        try{action();}catch(Exception ex){MessageBox.Show(w,ex.Message,"MW S1.1",MessageBoxButton.OK,MessageBoxImage.Warning);}
    }
    void Hook(string name,Action action){Btn(name).Click+=delegate{Guard(action);};}
    Studio(bool test){
        using(var s=Assembly.GetExecutingAssembly().GetManifestResourceStream("View.xaml"))w=(Window)XamlReader.Load(s);
        var area=SystemParameters.WorkArea;
        double scale=Math.Min(1.0,Math.Min((area.Width-18)/w.MinWidth,(area.Height-48)/w.MinHeight));
        if(scale<1){
            w.MinWidth*=scale;w.MinHeight*=scale;
            ((FrameworkElement)w.Content).LayoutTransform=new ScaleTransform(scale,scale);
        }
        w.Width=Math.Min(w.Width,SystemParameters.WorkArea.Width);
        w.Height=Math.Min(w.Height,SystemParameters.WorkArea.Height);
        if(!test && File.Exists(setting)){
            try{
                var lines=File.ReadAllLines(setting);
                if(lines.Length==2){if(Path.IsPathRooted(lines[0]))folder=lines[0];dark=lines[1]!="light";}
            }catch(IOException){}catch(UnauthorizedAccessException){}
        }
        Palette();
        foreach(var n in names){
            int index=modes.Count;
            var b=new Button{Content=n,Padding=new Thickness(12,5,12,5),Margin=new Thickness(0,0,3,0)};
            b.Click+=delegate{mode=index;Refresh();};
            Get<StackPanel>("Modes").Children.Add(b);modes.Add(b);
        }
        foreach(var label in new[]{"蓝牙连接","直连邻居","待发队列","收件箱","空闲内存"}){
            var block=new StackPanel();
            block.Children.Add(new TextBlock{Text=label,Foreground=ColorOf("Sub"),FontSize=12});
            ((TextBlock)block.Children[0]).SetResourceReference(TextBlock.ForegroundProperty,"Sub");
            var metric=new TextBlock{FontFamily=new FontFamily("Segoe UI"),FontSize=21,FontWeight=FontWeights.SemiBold,Margin=new Thickness(0,2,0,0)};
            metrics.Add(metric);block.Children.Add(metric);
            var card=new Border{Child=block};
            if(metrics.Count>1){card.BorderThickness=new Thickness(1,0,0,0);card.SetResourceReference(Border.BorderBrushProperty,"Line");card.Padding=new Thickness(20,0,0,0);}
            Get<System.Windows.Controls.Primitives.UniformGrid>("Stats").Children.Add(card);
        }
        string[] labels={"节点状态","邻居","路由表","队列","统计","诊断","链路","换路记录","快照","帮助"};
        string[] commands={"status","neighbors","routes","queue","stats","diag","links","changes","studio","help"};
        for(int i=0;i<commands.Length;i++){
            var cmd=commands[i];
            var b=new Button{Content=labels[i],FontSize=12,Margin=new Thickness(0,0,5,3),Padding=new Thickness(10,5,10,5),ToolTip=cmd+(i>=6&&i<=8?" · RV2.2":"")};
            b.Tag=cmd;
            b.Click+=delegate{Guard(()=>Submit(cmd,true));};
            Get<WrapPanel>("Commands").Children.Add(b);
        }
        Box("Target").SelectionChanged+=delegate{UpdateCommands();};
        Box("Filter").ItemsSource=new[]{"全部事件","异常警告","收发数据","蓝牙手机","路由队列","状态记录","操作指令"};Box("Filter").SelectedIndex=0;
        Box("Ending").ItemsSource=new[]{"CR + LF","LF","CR","无换行","HEX 发送"};Box("Ending").SelectedIndex=0;
        Box("Filter").SelectionChanged+=delegate{Refresh();};
        Field("Search").TextChanged+=delegate{Txt("Watermark").Visibility=Visible(Field("Search").Text.Length==0);Refresh();};
        Field("Input").TextChanged+=delegate{Txt("Prompt").Visibility=Visible(Field("Input").Text.Length==0);};
        Field("Input").KeyDown+=delegate(object sender,KeyEventArgs e){if(e.Key==Key.Enter){e.Handled=true;Guard(()=>Submit(Field("Input").Text,false));}};
        Hook("Lab",OpenLab);
        Hook("Recent",delegate{recent=!recent;Refresh();});
        Hook("Send",()=>Submit(Field("Input").Text,false));
        Hook("Pause",delegate{paused=!paused;Btn("Pause").Content=paused?"继续":"暂停";if(!paused)Refresh();Update();});
        Hook("Clear",delegate{foreach(var d in Selected()){d.History.Clear();d.Sections.Reset();}Refresh();Info("已清除显示缓存，磁盘原始记录仍保留");});
        Hook("Split",delegate{split=!split;if(split)current=null;Sidebar();Refresh();});
        Hook("Theme",delegate{dark=!dark;Palette();Sidebar();Refresh();Save();});
        Hook("Mark",Mark);Hook("Export",Export);
        Hook("Poll",delegate{
            var d=current??devices.FirstOrDefault();
            if(d==null||!d.Connected||d.Generic)return;
            d.Polling=!d.Polling;d.NextPoll=DateTime.MinValue;
            Info(d.Name+(d.Polling?" · 每 5 秒读取一次状态":" · 自动刷新已关闭"));Update();
        });
        Hook("Connect",Connect);Hook("Try",Demo);Hook("Demo",Demo);Hook("Import",Import);
        Hook("Folder",delegate{Directory.CreateDirectory(folder);Process.Start(new ProcessStartInfo(folder){UseShellExecute=true});});
        Hook("Choose",delegate{
            using(var dialog=new System.Windows.Forms.FolderBrowserDialog{Description="选择新连接的日志文件夹，已连接设备保持原路径",SelectedPath=folder}){
                if(dialog.ShowDialog()==System.Windows.Forms.DialogResult.OK){
                    folder=dialog.SelectedPath;Save();Info("新连接将保存到 "+folder);
                }
            }
        });
        w.Closing+=delegate{
            timer.Stop();
            foreach(var d in devices)d.Closing=true;
            foreach(var d in devices)d.Join(1300);
        };
        Info("就绪   ·   默认只监听，实串口连接后自动记录");
        Sidebar();Refresh();
        timer.Tick+=delegate{Tick();};
        if(!test)timer.Start();
    }
    Visibility Visible(bool shown){return shown?Visibility.Visible:Visibility.Collapsed;}
    IEnumerable<Device> Selected(){return devices.Where(x=>current==null||x==current);}
    void Focus(Device d){
        current=d;if(d!=null){split=false;if(d.Connected)Box("Target").SelectedItem=d;}
        Sidebar();Refresh();
    }
    void Sidebar(){
        var panel=Get<StackPanel>("Devices");panel.Children.Clear();deviceLabels.Clear();
        var all=new Button{Content="▤    全部设备",HorizontalContentAlignment=HorizontalAlignment.Left,Padding=new Thickness(12,10,10,10),
            Foreground=ColorOf(current==null?"Accent":"Ink"),Background=current==null?ColorOf("Select"):Brushes.Transparent};
        all.Click+=delegate{Focus(null);};panel.Children.Add(all);
        if(devices.Count==0)panel.Children.Add(new TextBlock{Text="尚未添加设备",Foreground=ColorOf("Sub"),Margin=new Thickness(12,19,0,0)});
        foreach(var d in devices){
            var stack=new StackPanel();
            var title=new TextBlock{FontWeight=FontWeights.SemiBold,Text=d.Name,MaxWidth=120,HorizontalAlignment=HorizontalAlignment.Left};
            stack.Children.Add(title);
            var label=new TextBlock{FontSize=11.5,Margin=new Thickness(0,5,0,0)};
            deviceLabels.Add(d,label);stack.Children.Add(label);
            var card=new Button{Content=stack,Padding=new Thickness(12,11,26,11),HorizontalContentAlignment=HorizontalAlignment.Left,
                ToolTip=d.Label+"   "+d.FilePath,Background=d==current?ColorOf("Select"):ColorOf("Field")};
            card.Click+=delegate{Focus(d);};
            var grid=new Grid{Margin=new Thickness(0,8,0,0)};grid.Children.Add(card);
            var close=new Button{Content="×",FontSize=16,Foreground=ColorOf("Sub"),Background=Brushes.Transparent,HorizontalAlignment=HorizontalAlignment.Right,VerticalAlignment=VerticalAlignment.Top,Padding=new Thickness(7,2,7,2),ToolTip="断开并移除，磁盘日志保留"};
            close.Click+=delegate{Guard(()=>Remove(d));};grid.Children.Add(close);panel.Children.Add(grid);
        }
        var target=Box("Target");object previous=target.SelectedItem;
        target.Items.Clear();
        foreach(var d in devices.Where(v=>!v.Demo&&!v.Import&&!v.Done))target.Items.Add(d);
        if(target.Items.Count>1)target.Items.Add("全部实串口");
        if(target.Items.Count==0)target.Items.Add("未连接串口");
        target.SelectedIndex=previous is Device && target.Items.Contains(previous)?target.Items.IndexOf(previous):0;
        Btn("Demo").Content=devices.Any(d=>d.Demo)?"退出演示":"模拟演示";
        Update();
    }
    void UpdateCommands(){
        var choice=Box("Target").SelectedItem;
        var targets=devices.Where(d=>d.Connected && (choice==d||choice as string=="全部实串口")).ToList();
        Btn("Send").IsEnabled=targets.Count>0;
        Get<WrapPanel>("Commands").IsEnabled=devices.Any(d=>d.Demo) || (targets.Count>0 && targets.All(d=>!d.Generic));
    }
    void Update(){
        int live=devices.Count(d=>d.Connected);
        Txt("Count").Text=live+" 已连接";
        bool demo=devices.Any(d=>d.Demo);
        foreach(var pair in deviceLabels){
            Device d=pair.Key;var label=pair.Value;
            label.Text=d.Demo?"●  模拟 · "+d.Info.Version:d.Import?"◇  历史日志":d.Connected?"●  "+d.Label:d.Done?"○  已断开":"○  连接中";
            label.Foreground=ColorOf(d.Demo?"Warn":d.Connected?"Accent":"Sub");
        }
        long bytes=devices.Sum(d=>Interlocked.Read(ref d.Bytes));
        Txt("Volume").Text=bytes<1024?bytes+" B":bytes<1048576?(bytes/1024.0).ToString("F1")+" KiB":(bytes/1048576.0).ToString("F1")+" MiB";
        var one=current??devices.FirstOrDefault();
        var n=one==null?new Node():one.Info;
        Btn("Mark").IsEnabled=live>0;
        Btn("Export").IsEnabled=devices.Count>0;
        Btn("Poll").IsEnabled=one!=null&&one.Connected&&!one.Generic;
        Btn("Poll").Content=one!=null&&one.Polling&&one.Connected?"自动刷新：5 秒":"自动刷新：关";
        Btn("Poll").Foreground=ColorOf(one!=null&&one.Polling?"Accent":"Sub");
        Txt("Summary").Text=one==null?"节点概览   /   等待设备":one.Name+"   /   "+n.Summary;
        Txt("Mode").Text=paused?"显示已暂停":demo?"模拟演示 · 非实测":live>0?"●  正在记录":devices.Any(x=>x.Import)?"历史日志 · 导入时刻":"离线";
        Txt("Mode").Foreground=ColorOf(demo||paused?"Warn":"Accent");
        var data=new[]{n.Ble,n.Peers,n.Queue,n.Mail,n.Heap};
        for(int i=0;i<data.Length;i++)metrics[i].Text=data[i];
        long skipped=devices.Sum(d=>Interlocked.Read(ref d.Skipped));
        Txt("Footer").Text=(skipped>0?"界面跳过 "+skipped+" 行    ":"")+"警告与异常 "+devices.Sum(x=>x.Info.Warnings)+"    ·    "+(demo?"模拟数据":live>0?"原始记录开启":"本地模式");
        UpdateCommands();
        Btn("Split").IsEnabled=devices.Count>1;
        Btn("Split").Content=split?"合并":"分屏";
        Btn("Pause").Foreground=ColorOf(paused?"Warn":"Ink");

    }
    [STAThread] public static int Main(string[] args){
        try{
            var app=new Application();
            bool test=args.Length>0&&args[0]=="--self-test";
            var s=new Studio(test);
            if(test){s.Test();return 0;}
            return app.Run(s.w);
        }catch(Exception ex){
            if(args.Length==0)MessageBox.Show(ex.Message,"MW S1.1 启动失败");
            else File.WriteAllText("test-error.txt",ex.ToString());
            return 1;
        }
    }
}
}
