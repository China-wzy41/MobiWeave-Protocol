using System;
using System.IO;
using System.IO.Ports;
using System.Linq;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using Microsoft.Win32;

namespace MW {
internal partial class Studio {
    bool Available(){
        if(devices.Any(d=>d.Demo)){Info("请先退出模拟演示");return false;}
        if(devices.Count>=4){Info("最多同时查看四台设备，请先移除一个来源");return false;}
        return true;
    }
    void Add(Device d){
        if(devices.Any(v=>v.Name==d.Name))d.Name+=" · "+(devices.Count+1);
        devices.Add(d);
        current=d;split=false;
        paused=false;Btn("Pause").Content="暂停";
        Sidebar();Refresh();Box("Target").SelectedItem=d.Import?Box("Target").SelectedItem:d;
        d.Start();
        Info(d.Import?"时间列为导入时刻   ·   仅显示最近的日志":"正在打开 "+d.Port+"   ·   "+d.Folder);
    }
    void Import(){
        if(!Available())return;
        var dialog=new OpenFileDialog{Title="打开串口原始日志",Filter="串口日志|*.txt;*.log;*.jsonl;*.bin|所有文件|*.*"};
        if(dialog.ShowDialog(w)==true)Add(new Device{Import=true,Name=Path.GetFileName(dialog.FileName),FilePath=dialog.FileName});
    }
    void Connect(){
        if(!Available())return;
        var p=new StackPanel{Margin=new Thickness(24,20,24,21)};
        var dialog=new Window{Title="连接串口",Owner=w,Width=420,SizeToContent=SizeToContent.Height,
            WindowStartupLocation=WindowStartupLocation.CenterOwner,ResizeMode=ResizeMode.NoResize,Background=ColorOf("Panel"),
            Foreground=ColorOf("Ink"),Content=p,FontFamily=w.FontFamily,FontSize=13,ShowInTaskbar=false};
        dialog.Resources=w.Resources;
        Action<string> label=s=>p.Children.Add(new TextBlock{Text=s,Foreground=ColorOf("Sub"),Margin=new Thickness(0,10,0,6)});
        var select=new ComboBox{MinHeight=35};
        Action scan=delegate{
            select.ItemsSource=SerialPort.GetPortNames().Where(n=>!devices.Any(d=>d.Port==n&&!d.Done)).OrderBy(s=>s).ToArray();
            select.SelectedIndex=0;
        };
        var reload=new Button{Content="刷新",Margin=new Thickness(7,0,0,0)};
        reload.Click+=delegate{Guard(scan);};
        p.Children.Add(new TextBlock{Text="添加设备",FontSize=19,FontWeight=FontWeights.SemiBold});
        label("可用串口");
        var row=new DockPanel();DockPanel.SetDock(reload,Dock.Right);row.Children.Add(reload);row.Children.Add(select);p.Children.Add(row);
        label("设备名称（可选）");var name=new TextBox{MaxLength=18,MinHeight=34};p.Children.Add(name);
        label("解析方式");var profile=new ComboBox{ItemsSource=new[]{"织网节点  ·  RV2.1 / RV2.2","通用串口  ·  保留原文"},SelectedIndex=0};p.Children.Add(profile);
        label("波特率                   数据位         校验           停止位");
        var baud=new TextBox{Text="115200",Width=108};
        var bits=new ComboBox{ItemsSource=new[]{"8","7","6","5"},SelectedIndex=0,Width=66,Margin=new Thickness(8,0,0,0)};
        var parity=new ComboBox{ItemsSource=new[]{"无","奇","偶"},SelectedIndex=0,Width=76,Margin=new Thickness(8,0,0,0)};
        var stop=new ComboBox{ItemsSource=new[]{"1","2"},SelectedIndex=0,Width=70,Margin=new Thickness(8,0,0,0)};
        var options=new StackPanel{Orientation=Orientation.Horizontal};
        options.Children.Add(baud);options.Children.Add(bits);options.Children.Add(parity);options.Children.Add(stop);p.Children.Add(options);
        var tip=new TextBlock{Foreground=ColorOf("Sub"),Margin=new Thickness(0,16,0,16),TextWrapping=TextWrapping.Wrap,LineHeight=21};
        select.SelectionChanged+=delegate{tip.Text=select.SelectedItem==null?"未发现可用串口，连接 USB 后点击刷新。":"连接后自动保存接收原文和发送记录。请在分享前检查配对码和设备信息。";};
        scan();if(select.SelectedItem==null)tip.Text="未发现可用串口，连接 USB 后点击刷新。";
        p.Children.Add(tip);
        var open=new Button{Content="开始监听",Style=(Style)w.Resources["Primary"],IsDefault=true};p.Children.Add(open);
        open.Click+=delegate{
            int rate;
            if(select.SelectedItem==null){tip.Text="请选择可用串口";return;}
            if(!Int32.TryParse(baud.Text,out rate)||rate<=0){tip.Text="请输入有效波特率";return;}
            string port=select.SelectedItem.ToString();
            var device=new Device{Port=port,Name=String.IsNullOrWhiteSpace(name.Text)?port:name.Text.Trim(),Baud=rate,
                Bits=8-bits.SelectedIndex,ParityMode=(Parity)parity.SelectedIndex,Stop=stop.SelectedIndex==0?StopBits.One:StopBits.Two,
                Generic=profile.SelectedIndex==1,Folder=folder};
            dialog.DialogResult=true;
            Add(device);
        };
        dialog.ShowDialog();
    }
}
}
