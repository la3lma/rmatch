using System.Reflection;
using Re=Resharp.Regex;
using System.Text.Json;
const BindingFlags bf=BindingFlags.NonPublic|BindingFlags.Public|BindingFlags.Instance;
static object GetField(object target,string name) {
 var t=target.GetType();
 var fld=t.GetFields(bf).SingleOrDefault(f=>f.Name.TrimEnd('@')==name);
 if(fld!=null) return fld.GetValue(target)!;
 var prop=t.GetProperty(name,bf);
 if(prop!=null)return prop.GetValue(target)!;
 throw new Exception(t+" expected "+name+" have "+string.Join(',',t.GetFields(bf).Select(x=>x.Name)));
}
var root="../workdata";
foreach(var c in File.ReadAllText("../cases.txt").Trim().Split(',')){
 foreach(var row in File.ReadLines(Path.Combine(root,c,"patterns.tsv"))){
  var p=row.Split('\t');
  var pat=p[1].Replace("_",@"\_");
  var r=new Re(pat,Resharp.ResharpOptions.HighThroughputDefaults);
  var matcher=GetField(r,"matcher");
  var opt=GetField(matcher,"utf16Optimizations");
  var mo=GetField(opt,"MatchOverride");
  var has=(bool)GetField(mo,"IsValueSome");
  string mode=has?GetField(mo,"Value").GetType().Name:"no-override";
  Console.WriteLine($"{c},{p[0]},{p[1].Length},{mode}");
 }
}
