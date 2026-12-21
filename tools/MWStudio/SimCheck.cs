using System;
using System.IO;
using System.Linq;
using System.Windows.Controls;

namespace MW {
internal partial class Studio {
    void SimCheck(){
        dark=true;Palette();split=false;Sidebar();Refresh();
        var captain=devices[0];
        foreach(string cmd in new[]{"status","neighbors","routes"}) Submit(cmd,true);
        var heads=captain.History.Where(e=>e.IsHeader&&e.Tag=="指令").ToArray();
        Check(heads.Length==3 && heads.Count(e=>e.Section.Latest)==1 && heads[2].Section.Caption.Contains("路由表"),"三次查询分组及最新高亮");
        Shot("queries.png",1200,874);
        recent=true;Refresh();
        Check(panes[0].Items.Count==4 && panes[0].Items.Cast<Entry>().All(x=>x.Section==heads[2].Section),"只看最新查询");
        DemoQuery(devices[1],"diag");split=true;Refresh();
        Check(panes[0].Items.Count==4&&panes[1].Items.Count==6,"不同设备独立保留最新一组");
        Shot("sections.png");
        split=false;recent=false;Refresh();
        var source=new Device{Name="离线测试",Import=true};
        Store(source,new Entry("---- RV2.1  节点状态 ----"));
        Store(source,new Entry("本机    1 号 · 队长 · 运行中"));
        Store(source,new Entry("11 n=1 DATA_RX a=2 b=1"));
        Store(source,new Entry("---- RV2.2  直连邻居 · 1 条 ----"));
        Check(source.History.Count(x=>x.IsHeader)==2 && source.History[2].Section==null && source.History[1].Section.Number==1,"导入识别版本标题，异步事件不混入查询");
        var test=new Lab(this,true);
        test.view.Opacity=0;
        test.view.ShowActivated=false;test.view.ShowInTaskbar=false;test.view.Show();
        Shot("lab-ready.png",1030,748,test.view);
        test.Start(false);test.Advance();int start=test.run.Total.Sent;
        test.Pause();test.Advance();Check(start>0&&test.run.Total.Sent==start,"模拟暂停");
        test.Pause();test.Advance();test.Stop();Check(!test.Running&&test.run.Total.Sent>start&&!test.run.Done,"继续及中止时保留部分结果");
        test.Start(false);
        for(int i=0;i<110&&test.Running;i++)test.Advance();
        Check(test.run.Done&&test.run.Total.Sent==1000&&test.run.Plan.From=="A"&&test.run.Plan.To=="B","窗口默认 A 到 B 一千包");
        Shot("lab.png",1030,748,test.view);
        test.run.Export("offline-1000.csv");
        Check(File.ReadAllLines("offline-1000.csv").Length==1006,"导出 1000 条逐包记录和统计");
        var repeat=new PacketRun(TestPlan.Load(test.run.Plan.Values()));
        while(!repeat.Done)repeat.Step();
        Check(repeat.Data.SequenceEqual(test.run.Data),"同种子整组逐包复现");
        var to=(ComboBox)test.view.FindName("To");
        to.SelectedIndex=0;
        Check(!((Button)test.view.FindName("StartRun")).IsEnabled,"窗口拒绝同板测试");
        to.SelectedIndex=3;
        ((ComboBox)test.view.FindName("Ack")).SelectedIndex=1;
        test.Start(false);
        for(int i=0;i<110&&test.Running;i++)test.Advance();
        Check(test.run.Plan.To=="D"&&test.run.Done&&test.run.Total.Extra==0&&test.run.Total.Confirmed==0,"切到 A → D 单发并重跑");
        Shot("lab-single.png",966,710,test.view);
        test.view.Close();
        var p=new TestPlan{Packets=1000,Rounds=3,Loss=0,AckLoss=100,Retries=2};
        var r=new PacketRun(p);
        while(!r.Done)r.Step();
        Check(r.Total.Unique==3000&&r.Total.Confirmed==0&&r.Total.Duplicates==6000&&r.Total.Attempts==9000&&r.Rounds.All(x=>x.Unique==1000),"确认全丢时三轮去重和计数");
        p.Loss=100;r=new PacketRun(p);while(!r.Done)r.Step();
        Check(r.Total.Unique==0&&r.Total.Missing==3000&&r.Total.Extra==6000&&r.Outcome=="未达标","数据全丢和有限重发");
        p.Ack=false;p.Loss=0;r=new PacketRun(p);while(!r.Done)r.Step();
        Check(r.Total.Unique==3000&&r.Total.Extra==0&&r.Elapsed==2999L*p.Interval+p.Delay,"单发模式时钟和无重试");
        var trial=new TestPlan{Packets=100000,Rounds=2,Loss=100,Retries=10,Timeout=600000};
        var large=new PacketRun(trial);
        while(!large.Done)large.Step();
        Check(large.Total.Sent==200000 && large.Total.Attempts==2200000 && large.Elapsed>Int32.MaxValue,"二十万包与长时钟上限");
        var invalid=p.Values();invalid[1]=invalid[0];bool rejected=false;
        try{TestPlan.Load(invalid);}catch(FormatException){rejected=true;}
        Check(rejected,"拦截同板传输");
        string[] invalids={"超范围","0","-1","109","NaN","100.1","11","1","0","-1","200"};
        int bad=0;
        for(int i=0;i<invalids.Length;i++){
            var a=new TestPlan().Values();a[3+i]=invalids[i];
            try{TestPlan.Load(a);}catch(FormatException){bad++;}
        }
        Check(bad==invalids.Length,"拒绝非法参数");
        var live=new Device{Name="分组测试"};
        Store(live,new Entry("status","指令"));
        Store(live,new Entry("routes","指令"));
        Store(live,new Entry("---- RV2.2  节点状态 ----"));
        Store(live,new Entry("本机    1 号 · 队长 · 运行中"));
        Store(live,new Entry("---- RV2.2  路由表 · 2 条 ----"));
        Check(live.History[3].Section==live.History[0].Section && !live.History[3].Section.Latest &&
              live.History[4].Section==live.History[1].Section && live.Info.State=="运行中","快速连续查询按标题归组");
        Store(live,new Entry("diag","指令"));
        Store(live,new Entry("---- RV2.2  只读诊断 ----"));
        Store(live,new Entry("错误码    ESP_FAIL (0xFFFFFFFF)"));
        Check(live.History.Last().Section.Latest&&live.History.Last().Tag=="异常","异常行保留在诊断组中");
    }
}
}
