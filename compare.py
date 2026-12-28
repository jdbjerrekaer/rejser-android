# The first trips on the screen against the service's own answer.
import re,subprocess,datetime,sys,xml.etree.ElementTree as ET
import json,urllib.parse,urllib.request
def plan(**q): return json.load(urllib.request.urlopen(urllib.request.Request("https://api.transitous.org/api/v5/plan?"+urllib.parse.urlencode(q),headers={"User-Agent":"Rejser/0.1 (check; +https://github.com/jdbjerrekaer/rejser-android)"}),timeout=20))
from zoneinfo import ZoneInfo
A=["adb","-s","emulator-5554"]
subprocess.run(A+["shell","uiautomator","dump","/sdcard/u.xml"],capture_output=True)
x=subprocess.run(A+["shell","cat","/sdcard/u.xml"],capture_output=True,text=True).stdout
t=[n.get("text") for n in ET.fromstring(x[x.find("<hier"):]).iter("node") if n.get("text")]
# The bus's own time, then the planned one if it is late, then the arrival.
shown=[c[0]+" → "+c[-1] for y in t if " → " in y for c in [re.findall(r"\d\d:\d\d",y)] if len(c)>1]
r=plan(fromPlace=sys.argv[1],toPlace=sys.argv[2],numItineraries=5)
hm=lambda s:datetime.datetime.fromisoformat(s.replace("Z","+00:00")).astimezone(ZoneInfo("Europe/Copenhagen")).strftime("%H:%M")
raw=[hm(next(l["startTime"] for l in i["legs"] if l["mode"]!="WALK"))+" → "+hm(i["endTime"]) for i in r["itineraries"]]
print("shown",shown); print("raw  ",raw); print("SAME" if shown and all(s in raw for s in shown) else "DIFFERENT")
