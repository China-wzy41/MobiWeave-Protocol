using System;
using System.IO;
using System.Linq;
using System.Text;
using System.Reflection;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Media;
using System.Windows.Threading;
using System.Windows.Markup;
using Microsoft.Win32;

namespace MW {
internal partial class Studio {
    Lab lab;
    void OpenLab(){
        if(lab==null)lab=new Lab(this);
        if(!lab.view.IsVisible){
            lab.view.Closed+=delegate{ lab=null; };
            lab.view.Show();
        }
        if(lab.view.WindowState==WindowState.Minimized)lab.view.WindowState=WindowState.Normal;
        lab.view.Activate();
    }
    internal sealed class Lab {
        public readonly Window view;
        readonly Studio host;
        readonly TextBox[] inputs=new TextBox[11];
        readonly Border[] tiles=new Border[100];
        readonly TextBlock[] metrics=new TextBlock[4];
        readonly ComboBox speed=new ComboBox();
        readonly DispatcherTimer clock=new DispatcherTimer{Interval=TimeSpan.FromMilliseconds(50)};
        public PacketRun run;
        public bool Running,Paused;
        int half;
        readonly string configPath=Path.Combine(Config,"simulation-11.txt");
        T Find<T>(string name) where T:FrameworkElement{return (T)view.FindName(name);}
        TextBlock Text(string id){return Find<TextBlock>(id);}
        ComboBox Pick(string id){return Find<ComboBox>(id);}
        Button Button(string id){return Find<Button>(id);}
        Brush Brush(string key){return host.ColorOf(key);}
        string ColorKey(int status){return status==0?"Accent":status==1?"Blue":status==2?"Warn":"Error";}
        void Note(string message,bool warning=false){
            Text("Notice").Text=message;
            Text("Notice").Foreground=Brush(warning?"Warn":"Sub");
        }
        public Lab(Studio owner,bool testing=false){
            host=owner;
            using(var resource=Assembly.GetExecutingAssembly().GetManifestResourceStream("Lab.xaml"))
                view=(Window)XamlReader.Load(resource);
            view.Owner=owner.w;
            view.Resources=owner.w.Resources;
            var area=SystemParameters.WorkArea;
            double scale=Math.Min(1,Math.Min((area.Width-18)/view.MinWidth,(area.Height-48)/view.MinHeight));
            if(scale<1){
                view.MinWidth*=scale;view.MinHeight*=scale;
                ((FrameworkElement)view.Content).LayoutTransform=new ScaleTransform(scale,scale);
            }
            view.Width=Math.Min(view.Width,area.Width);view.Height=Math.Min(view.Height,area.Height);
            Pick("From").ItemsSource=TestPlan.Boards.Select(b=>b+" 板").ToArray();
            Pick("To").ItemsSource=TestPlan.Boards.Select(b=>b+" 板").ToArray();
            Pick("Ack").ItemsSource=new[]{"逐跳确认  ·  超时可重试","单发  ·  不等确认，不重试"};
            Pick("Inspect").ItemsSource=new[]{"全部数据包","有过重试","未收到","已收未确认"};
            Pick("Inspect").SelectedIndex=0;
            speed.ItemsSource=new[]{"演示 · 慢速","演示 · 标准","快速","极速"};
            speed.SelectedIndex=1; speed.ToolTip="只影响进度播放速度，不影响模拟结果和虚拟时钟";
            var titles=new[]{"每轮包数","测试轮数","发包间隔  ms","载荷  字节","数据丢失率  %","确认丢失率  %","最多重试  次","确认超时  ms","单程时延  ms","随机种子","唯一收包合格线  %","播放速度"};
            var hints=new[]{"1 至 100000，每次合计最多 20 万包","1 至 100","相邻源包起发时间的最小间隔，0 至 600000","1 至 108，仅用于估计有效数据量","0 至 100，每次独立抽样","0 至 100，数据到达后再抽样","0 至 10，不含首次发送","2 至 600000，不能小于往返时延","1 至 30000，单向固定延迟","0 至 2147483647，相同参数和种子可复现","0 至 100，按全部轮次合计判断","仅影响界面播放，不改变结果"};
            for(int i=0;i<titles.Length;i++){
                var group=new StackPanel{VerticalAlignment=VerticalAlignment.Center,Margin=i%2==0?new Thickness(0,1,6,1):new Thickness(6,1,0,1),ToolTip=hints[i]};
                var title=new TextBlock{Text=titles[i],FontSize=12,Margin=new Thickness(1,1,0,4)};
                title.SetResourceReference(TextBlock.ForegroundProperty,"Sub");
                group.Children.Add(title);
                if(i==11)group.Children.Add(speed);
                else{
                    inputs[i]=new TextBox{Height=32,MaxLength=12,ToolTip=hints[i]};
                    AutomationName(inputs[i],titles[i]);
                    group.Children.Add(inputs[i]);
                }
                Find<UniformGrid>("Fields").Children.Add(group);
            }
            var labels=new[]{"唯一收包率","唯一接收","未收到","已确认"};
            for(int i=0;i<4;i++){
                var panel=new StackPanel();
                var lbl=new TextBlock{Text=labels[i],FontSize=12};
                lbl.SetResourceReference(TextBlock.ForegroundProperty,"Sub");
                panel.Children.Add(lbl);
                metrics[i]=new TextBlock{FontSize=22,FontWeight=FontWeights.SemiBold,FontFamily=new FontFamily("Segoe UI"),Margin=new Thickness(0,2,0,0)};
                panel.Children.Add(metrics[i]);Find<UniformGrid>("Values").Children.Add(panel);
            }
            for(int i=0;i<100;i++){
                tiles[i]=new Border{CornerRadius=new CornerRadius(2),Margin=new Thickness(2)};
                Find<UniformGrid>("Tiles").Children.Add(tiles[i]);
            }
            var plan=new TestPlan();
            if(!testing && File.Exists(configPath)){
                try{plan=TestPlan.Load(File.ReadAllLines(configPath));}
                catch(Exception){Note("上次的配置无法读取，已恢复默认值。",true);}
            }
            Fill(plan);
            Button("Defaults").Click+=delegate{Fill(new TestPlan());speed.SelectedIndex=1;Edited();};
            Button("StartRun").Click+=delegate{Start(!testing);};
            Button("StopRun").Click+=delegate{Stop();};
            Button("PauseRun").Click+=delegate{Pause();};
            Button("SaveReport").Click+=delegate{host.Guard(SaveReport);};
            Pick("Inspect").SelectionChanged+=delegate{RenderRows();};
            foreach(var input in inputs)input.TextChanged+=delegate{Edited();};
            foreach(var id in new[]{"From","To","Ack"})Pick(id).SelectionChanged+=delegate{Edited();};
            Find<Border>("Track").SizeChanged+=delegate{SetBar();};
            clock.Tick+=delegate{Advance();};
            view.Closed+=delegate{clock.Stop();Running=false;};
            Edited();Render();
        }
        static void AutomationName(UIElement element,string name){
            System.Windows.Automation.AutomationProperties.SetName(element,name);
        }
        void Fill(TestPlan plan){
            var a=plan.Values();
            Pick("From").SelectedIndex=Array.IndexOf(TestPlan.Boards,a[0]);
            Pick("To").SelectedIndex=Array.IndexOf(TestPlan.Boards,a[1]);
            Pick("Ack").SelectedIndex=plan.Ack?0:1;
            for(int i=0;i<inputs.Length;i++)inputs[i].Text=a[i+3];
        }
        TestPlan ReadPlan(){
            if(Pick("From").SelectedIndex<0||Pick("To").SelectedIndex<0||Pick("Ack").SelectedIndex<0)
                throw new FormatException("请选择发送板、接收板与传输模式");
            return TestPlan.Load(new[]{TestPlan.Boards[Pick("From").SelectedIndex],TestPlan.Boards[Pick("To").SelectedIndex],
                Pick("Ack").SelectedIndex==0?"1":"0"}.Concat(inputs.Select(x=>x.Text)).ToArray());
        }
        void Edited(){
            bool ack=Pick("Ack").SelectedIndex==0;
            for(int i=5;i<=7;i++){inputs[i].IsEnabled=ack;inputs[i].Opacity=ack?1:.4;}
            Text("Explain").Text=ack?"先等本跳确认，再发下一包。超时后随机等待 200 至 1,200 ms 重试。":"每包只发一次。收包率只统计接收端收到的不同包号。";
            try{
                var p=ReadPlan();
                Button("StartRun").IsEnabled=!Running;
                if(run==null){
                    Text("Route").Text=p.Route;
                    Text("Progress").Text=String.Format("{0:N0} 包 × {1} 轮   ·   共 {2:N0} 包",p.Packets,p.Rounds,p.Total);
                }
                Note(run==null?"发包间隔使用模拟时钟。相同参数与随机种子可以复现结果。":"右侧保留上次结果。开始新测试后将替换，必要时请先导出。");
            }catch(FormatException ex){Button("StartRun").IsEnabled=false;Note(ex.Message,true);}
        }
        public void Start(bool save){
            if(Running)return;
            TestPlan plan;
            try{plan=ReadPlan();}catch(FormatException ex){Note(ex.Message,true);return;}
            run=new PacketRun(plan);
            half=0;Running=true;Paused=false;
            Pick("Inspect").SelectedIndex=0;
            Note("按源包号去重。确认丢失时，接收端可能已收到该包。");
            if(save){
                try{Directory.CreateDirectory(Config);File.WriteAllLines(configPath,plan.Values());}
                catch(Exception){Note("参数未能写入本地，本次测试继续。",true);}
            }
            Render();
            if(save)clock.Start();
        }
        public void Pause(){
            if(!Running)return;
            Paused=!Paused;Render();
        }
        public void Stop(){
            if(!Running)return;
            Running=false;Paused=false;clock.Stop();
            Note("已停止，仅统计已模拟的源包。可以导出当前结果。");
            Render();
        }
        public void Advance(){
            if(!Running||Paused)return;
            int count=speed.SelectedIndex==0?++half%2:speed.SelectedIndex==1?10:speed.SelectedIndex==2?100:2000;
            if(count==0)return;
            for(int i=0;i<count&&!run.Done;i++)run.Step();
            if(run.Done){
                Running=false;clock.Stop();
                Note(String.Format("模拟完成   ·   有效载荷 {0:N0} 字节   ·   合格线 {1}%   ·   种子 {2}",run.Total.Unique*run.Plan.Payload,run.Plan.Target,run.Plan.Seed));
            }
            Render();
        }
        void SetBar(){
            Find<Border>("Bar").Width=run==null?0:Find<Border>("Track").ActualWidth*run.Total.Sent/run.Plan.Total;
        }
        void Render(){
            Button("PauseRun").IsEnabled=Running;Button("PauseRun").Content=Paused?"继续":"暂停";
            Button("SaveReport").IsEnabled=!Running&&run!=null&&run.Total.Sent>0;
            Button("StopRun").IsEnabled=Running;
            Button("StartRun").IsEnabled=!Running;
            Button("StartRun").Content=Running?"测试中":run==null?"开始测试":"重新测试";
            Find<DockPanel>("PlanPanel").IsEnabled=!Running;
            var s=run==null?new PacketStats():run.Total;
            bool ack=run!=null&&run.Plan.Ack;
            string stage=Running?(Paused?"已暂停":"模拟中"):run==null?"等待开始":run.Done?run.Outcome:"已停止";
            Text("Stage").Text=stage;
            Text("Stage").Foreground=Brush(stage=="未达标"?"Error":Paused?"Warn":"Accent");
            if(run!=null){
                var p=run.Plan;
                Text("Route").Text=p.Route+"   ·   "+(ack?"逐跳确认":"单发");
                Text("Progress").Text=String.Format("第 {0} / {1} 轮     {2:N0} / {3:N0} 包     {4:F1}%",1+Math.Max(0,s.Sent-1)/p.Packets,p.Rounds,s.Sent,p.Total,100.0*s.Sent/p.Total);
            }
            SetBar();
            Text("Time").Text=run==null?"模拟用时  —":String.Format("模拟用时  {0:N2} 秒",run.Elapsed/1000.0);
            metrics[0].Text=s.Sent==0?"—":s.Pdr.ToString("F2")+"%";
            metrics[0].Foreground=Brush(s.Sent==0?"Ink":s.Pdr>=run.Plan.Target?"Accent":"Warn");
            metrics[1].Text=s.Unique.ToString("N0");
            metrics[2].Text=s.Missing.ToString("N0");
            metrics[2].Foreground=Brush(s.Missing>0?"Error":"Ink");
            metrics[3].Text=ack?s.Confirmed.ToString("N0"):"—";
            Text("Details").Text=String.Format("发送尝试 {0:N0}     重发 {1:N0}     重复接收 {2:N0}     已收未确认 {3}     每次尝试收包率 {4}",
                s.Attempts,s.Extra,s.Duplicates,ack?(s.Unique-s.Confirmed).ToString("N0"):"—",
                s.Attempts==0?"—":(100.0*s.Received/s.Attempts).ToString("F2")+"%");
            for(int i=0;i<tiles.Length;i++){
                int pos=Math.Max(0,s.Sent-100)+i;
                if(pos>=s.Sent){tiles[i].Background=Brush("Field");tiles[i].ToolTip=null;continue;}
                var row=run.Data[pos];
                tiles[i].Background=Brush(ColorKey(row.Type(ack)));
                tiles[i].ToolTip="#"+row.Index+"   "+row.Result(ack)+"   发送 "+row.Tries+" 次，接收 "+row.Received+" 次";
            }
            RenderRows();
        }
        void RenderRows(){
            var rows=Find<ListBox>("Rows");int filter=Pick("Inspect").SelectedIndex;
            var hint=Text("Placeholder");
            if(run==null){rows.ItemsSource=null;return;}
            bool ack=run.Plan.Ack;
            var items=new System.Collections.Generic.List<object>();
            for(int i=run.Data.Count-1;i>=0&&items.Count<150;i--){
                var row=run.Data[i];
                if(filter==1&&row.Tries==1||filter==2&&row.Received>0||filter==3&&row.Type(ack)!=2)continue;
                items.Add(new{Id="#"+row.Index,Round=row.Round+" / "+row.Number,Attempts=row.Tries,Count=row.Received,
                    Span=row.End-row.Start,Status=row.Result(ack),Tone=Brush(ColorKey(row.Type(ack)))});
            }
            rows.ItemsSource=items;
            Text("RecordCount").Text="最近 "+items.Count+" 条 · 导出含全部";
            hint.Visibility=host.Visible(items.Count==0);
            hint.Text="暂无匹配记录";
        }
        void SaveReport(){
            if(run==null||Running)return;
            var pick=new SaveFileDialog{Title="导出电脑模拟报告",Filter="CSV 文件|*.csv",
                FileName="模拟_"+run.Plan.From+"到"+run.Plan.To+"_"+DateTime.Now.ToString("yyyyMMdd_HHmmss")+".csv"};
            if(pick.ShowDialog(view)!=true)return;
            run.Export(pick.FileName);
            Note("已导出 "+run.Total.Sent+" 条记录和分轮统计。");
        }
    }
}
}
