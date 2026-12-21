using System;
using System.IO;
using System.Text;
using System.Linq;
using System.Windows;
using System.Windows.Controls;
using Microsoft.Win32;
namespace MW {
internal partial class Studio {
    void Mark(){
        var panel=new StackPanel{Margin=new Thickness(22)};
        var dialog=new Window{Title="添加测试标记",Owner=w,Width=410,SizeToContent=SizeToContent.Height,
            WindowStartupLocation=WindowStartupLocation.CenterOwner,Background=ColorOf("Panel"),Foreground=ColorOf("Ink"),
            Resources=w.Resources,Content=panel,FontFamily=w.FontFamily,ResizeMode=ResizeMode.NoResize};
        panel.Children.Add(new TextBlock{Text="标记所有正在记录的串口，例如「断开 2 号中继」"});
        var input=new TextBox{Margin=new Thickness(0,12,0,15),MaxLength=120,Height=36};panel.Children.Add(input);
        var button=new Button{Content="保存标记",IsDefault=true,Style=(Style)w.Resources["Primary"]};
        button.Click+=delegate{
            if(String.IsNullOrWhiteSpace(input.Text))return;
            foreach(var d in devices.Where(x=>x.Connected))d.Mark(input.Text.Trim());
            dialog.DialogResult=true;
        };
        panel.Children.Add(button);dialog.Loaded+=delegate{input.Focus();};dialog.ShowDialog();
    }
    static string Cell(string text){
        string clean=(text??"").Replace("\t"," ").Replace("\r"," ").Replace("\n"," ");
        if(clean.TrimStart().Length>0 && "=+-@".Contains(clean.TrimStart()[0]))clean="'"+clean;
        return "\""+clean.Replace("\"","\"\"")+"\"";
    }
    void Export(){
        var snapshot=Selected().SelectMany(d=>d.History).Where(Match).OrderBy(e=>e.Order).ToArray();
        if(snapshot.Length==0){Info("没有可导出的匹配记录");return;}
        var dialog=new SaveFileDialog{Title="导出筛选后的内存记录，可能包括配对码等信息",Filter="CSV 文件|*.csv",
            FileName=(devices.Any(d=>d.Demo)?"模拟数据_":"MW_")+DateTime.Now.ToString("yyyyMMdd_HHmmss")+".csv"};
        if(dialog.ShowDialog(w)!=true)return;
        using(var output=new StreamWriter(dialog.FileName,false,new UTF8Encoding(true))){
            output.WriteLine("来源,电脑时间,设备,类型,完整消息键,中文解释,原始文本,查询分组");
            foreach(var e in snapshot)
                output.WriteLine(String.Join(",",new[]{e.Source,e.Stamp,e.Device,e.Tag,e.Key,e.Text,e.Raw,e.Section==null?"":e.Section.Caption}.Select(Cell)));
        }
        Info("已导出 "+snapshot.Length+" 行 · "+dialog.FileName);
    }
}
}
