package kr.family.praisesticker;

import static kr.family.praisesticker.Cloud.*;

import java.time.*;
import java.time.format.*;
import java.util.*;
import org.json.*;

final class Store {
  final Cloud db;
  JSONObject state, board;
  List<JSONObject> boards = new ArrayList<>(),
      logs = new ArrayList<>(),
      items = new ArrayList<>(),
      wishes = new ArrayList<>(),
      requests = new ArrayList<>(),
      notifications = new ArrayList<>(),
      childGameNotices = new ArrayList<>();
  boolean parent;
  int selectedRound = 0, score, streak;
  String best = "아직 없음";
  List<String> lastStamp = new ArrayList<>();

  Store(Cloud db) {
    this.db = db;
  }

  static String now() {
    return Instant.now().toString();
  }

  static String day(String iso) {
    try {
      return Instant.parse(iso).atZone(ZoneId.of("Asia/Seoul")).toLocalDate().toString();
    } catch (Exception e) {
      return iso.length() >= 10 ? iso.substring(0, 10) : iso;
    }
  }

  static String date(String iso) {
    try {
      return Instant.parse(iso)
          .atZone(ZoneId.of("Asia/Seoul"))
          .format(DateTimeFormatter.ofPattern("MM/dd HH:mm"));
    } catch (Exception e) {
      return iso;
    }
  }

  static JSONArray array(JSONObject o, String k) {
    JSONArray a = o == null ? null : o.optJSONArray(k);
    return a == null ? new JSONArray() : a;
  }

  int round() {
    return board.optInt("round");
  }

  String actor() {
    return parent ? "엄빠" : "강천";
  }

  void requireParent() throws Exception {
    if (!parent) throw new Exception("부모 화면에서만 사용할 수 있습니다.");
  }

  void login(boolean isParent, String pw) throws Exception {
    JSONObject fresh = db.get("meta/state", null);
    if (fresh == null) throw new Exception("기존 가족 데이터를 찾지 못했습니다.");
    if (isParent && !fresh.optString("parentPassword", "12345").equals(pw))
      throw new Exception("비밀번호가 틀렸습니다.");
    parent = isParent;
    load();
  }

  static void sortDate(List<JSONObject> a, String field, boolean desc) {
    a.sort((x, y) -> (desc ? -1 : 1) * x.optString(field).compareTo(y.optString(field)));
  }

  void load() throws Exception {
    JSONObject s = db.get("meta/state", null);
    if (s == null) throw new Exception("데이터를 찾지 못했습니다.");
    List<JSONObject> b = db.query("boards", null, null, null);
    b.sort(Comparator.comparingInt(x -> x.optInt("round")));
    JSONObject current = null;
    for (JSONObject x : b) {
      if (!x.has("luckyBoxes"))
        put(
            x,
            "luckyBoxes",
            x.optInt("luckyStep") > 0
                ? arr(obj("step", x.optInt("luckyStep"), "text", x.optString("luckyText")))
                : new JSONArray());
      if (selectedRound > 0 && x.optInt("round") == selectedRound) current = x;
    }
    if (current == null)
      for (JSONObject x : b)
        if (x.optString("status").equals("진행중") || x.optString("status").equals("완료")) {
          current = x;
          break;
        }
    if (current == null && !b.isEmpty()) current = b.get(b.size() - 1);
    if (current == null) throw new Exception("스티커판이 없습니다. 웹에서 첫 회차를 만들어주세요.");
    List<JSONObject> l = db.query("logs", "round", current.optInt("round"), null);
    sortDate(l, "date", true);
    List<JSONObject> i = db.query("items", null, null, null);
    sortDate(i, "obtainedDate", true);
    List<JSONObject> w = db.query("wishes", null, null, null);
    sortDate(w, "date", true);
    List<JSONObject> r = parent ? db.query("requests", "status", "대기 중", null) : new ArrayList<>(),
        n = parent ? db.query("notifications", "status", "대기 중", null) : new ArrayList<>();
    state = s;
    boards = b;
    board = current;
    logs = l;
    items = i;
    wishes = w;
    requests = r;
    notifications = n;
    childGameNotices = new ArrayList<>();
    if (!parent) for (JSONObject x : i)
      if (x.optString("usedByRole").equals("parent") && x.optString("parentUseNoticeStatus").equals("대기 중")) childGameNotices.add(x);
    if(parent && sum(l)>current.optInt("targetScore",30) && splitOverflow(current.optInt("round"))) { selectedRound=0;load();return; }
    score = sum(l);
    streak = streak(l);
    Map<String, Integer> counts = new LinkedHashMap<>();
    for (JSONObject x : l)
      if (x.optInt("score") > 0 && !x.optString("executor").equals("시스템"))
        counts.put(x.optString("reason"), counts.getOrDefault(x.optString("reason"), 0) + 1);
    int max = 0;
    best = "아직 없음";
    for (String k : counts.keySet())
      if (counts.get(k) > max) {
        best = k;
        max = counts.get(k);
      }
    if (score >= board.optInt("targetScore", 30) && !board.optString("status").equals("보상 수령 완료")) {
      complete(round());
      board = db.get("boards/" + round(), null);
      items = db.query("items", null, null, null);
      sortDate(items, "obtainedDate", true);
    }
  }

  static int sum(List<JSONObject> l) {
    int s = 0;
    for (JSONObject x : l) s += x.optInt("score");
    return s;
  }

  static int streak(List<JSONObject> l) {
    List<JSONObject> a = new ArrayList<>(l);
    sortDate(a, "date", true);
    int n = 0;
    for (JSONObject x : a) {
      if (x.optString("executor").equals("시스템")) continue;
      int s = x.optInt("score");
      if (s < 0) break;
      if (s > 0) n += s;
    }
    return n;
  }

  static boolean completion(JSONObject i) {
    return i.optString("type").equals("보상")
        && !i.optBoolean("gameRollover")
        && i.optString("gameSettlementDate").isEmpty()
        && !i.optString("name").matches(".*게임\\s*\\d+\\s*분.*이월.*");
  }

  static boolean retry(JSONObject i) {
    return i.optString("type", "랜덤박스").equals("랜덤박스")
        && i.optString("name").replaceAll("\\s+", "").matches("(?:룰렛)?다시(?:돌리기|뽑기)(?:권|1회|1회권)?");
  }

  static JSONObject item(int r, String name, String type) {
    return obj(
        "round",
        r,
        "name",
        name,
        "type",
        type,
        "status",
        "사용 전",
        "usedDate",
        "",
        "obtainedDate",
        now());
  }

  // Move already-earned points; never mint lifetime points or recalculate bonuses here.
  boolean splitOverflow(int sourceRound) throws Exception {
    final boolean[] changed={false};
    final List<Integer> completed=new ArrayList<>();
    db.transaction(tx->{
      changed[0]=false;completed.clear();
      JSONObject state=tx.get("meta/state"), source=tx.get("boards/"+sourceRound);
      List<JSONObject> logs=tx.query("logs","round",sourceRound);
      if(source==null)return;
      int target=source.optInt("targetScore",30), excess=sum(logs)-target;
      if(target<1 || excess<=0)return;
      List<JSONObject> all=tx.query("boards",null,null), rewards=tx.query("items","round",sourceRound);
      int max=sourceRound;for(JSONObject b:all)max=Math.max(max,b.optInt("round"));
      sortDate(logs,"date",true);
      List<JSONObject> moved=new ArrayList<>();
      List<JSONObject> retained=new ArrayList<>();
      for(JSONObject log:logs){
        int take=Math.min(Math.max(0,log.optInt("score")),excess);
        if(take==0)continue;
        JSONObject copy=new JSONObject(log.toString());put(copy,"score",take);moved.add(copy);
        put(log,"score",log.optInt("score")-take);retained.add(log);excess-=take;
        if(excess==0)break;
      }
      Collections.reverse(moved);
      int next=max+1, filled=0;
      List<JSONObject> allocations=new ArrayList<>(), newBoards=new ArrayList<>();
      for(JSONObject log:moved){
        int remaining=log.optInt("score"), part=0;
        while(remaining>0){
          if(filled==target){next++;filled=0;}
          if(filled==0)newBoards.add(obj("round",next,"targetScore",target,"reward",source.optString("reward"),"theme",source.optString("theme","rivals"),"status","진행중","luckyBoxes",new JSONArray(),"autoCarryFrom",sourceRound));
          int take=Math.min(target-filled,remaining);
          JSONObject copy=new JSONObject(log.toString());
          put(copy,"round",next);put(copy,"score",take);put(copy,"carrySource",log.optString("__id"));
          put(copy,"__carryId",log.optString("__id")+"-carry-"+next+"-"+(part++));allocations.add(copy);
          remaining-=take;filled+=take;
        }
      }
      // Preserve original log IDs when the entire entry moves (including undo references).
      for(JSONObject old:retained){
        List<JSONObject> pieces=new ArrayList<>();for(JSONObject x:allocations)if(x.optString("carrySource").equals(old.optString("__id")))pieces.add(x);
        if(old.optInt("score")==0 && pieces.size()==1){JSONObject x=pieces.get(0);tx.patch("logs/"+old.optString("__id"),obj("round",x.optInt("round"),"score",x.optInt("score")));allocations.remove(x);}
        else tx.patch("logs/"+old.optString("__id"),obj("score",old.optInt("score")));
      }
      for(JSONObject x:allocations){String id=x.optString("__carryId");x.remove("__carryId");x.remove("__id");x.remove("__path");x.remove("__updateTime");tx.set("logs/"+id,x);}
      tx.patch("boards/"+sourceRound,obj("status","보상 수령 완료"));
      boolean has=false;for(JSONObject reward:rewards)if(reward.optInt("round")==sourceRound && completion(reward))has=true;
      if(!has){JSONObject reward=item(sourceRound,source.optString("reward"),"보상");put(reward,"rewardSource","board-completion");tx.set("items/board-completion-"+sourceRound,reward);}
      for(JSONObject b:newBoards){
        int r=b.optInt("round");boolean full=r<next || filled==target;
        if(full){put(b,"status","보상 수령 완료");JSONObject reward=item(r,b.optString("reward"),"보상");put(reward,"rewardSource","board-completion");tx.set("items/board-completion-"+r,reward);}
        tx.set("boards/"+r,b);
      }
      tx.patch("meta/state",obj("carryRevision",state.optInt("carryRevision")+1));
      changed[0]=true;
    });
    return changed[0];
  }

  void complete(int round) throws Exception {
    db.transaction(
        tx -> {
          JSONObject b = tx.get("boards/" + round);
          List<JSONObject> l = tx.query("logs", "round", round),
              i = tx.query("items", "round", round);
          JSONObject existing = tx.get("items/board-completion-" + round);
          if (b == null
              || b.optString("status").equals("보상 수령 완료")
              || sum(l) < b.optInt("targetScore", 30)) return;
          JSONObject update = obj("status", "보상 수령 완료");
          if (!l.isEmpty()) {
            sortDate(l, "date", false);
            String start = day(l.get(0).optString("date")),
                end = day(l.get(l.size() - 1).optString("date"));
            put(
                update,
                "daysTaken",
                java.time.temporal.ChronoUnit.DAYS.between(
                        LocalDate.parse(start), LocalDate.parse(end))
                    + 1);
            put(update, "firstLogDate", start);
          }
          tx.patch("boards/" + round, update);
          boolean has = existing != null;
          for (JSONObject x : i) has |= completion(x);
          if (!has) {
            JSONObject reward = item(round, b.optString("reward"), "보상");
            put(reward, "rewardSource", "board-completion");
            tx.set("items/board-completion-" + round, reward);
          }
        });
  }

  void stamp(String reason, String detail, int amount, String operationId) throws Exception { stamp(reason,detail,amount,operationId,day(now())); }

  void stamp(String reason, String detail, int amount, String operationId, String effectiveDate) throws Exception {
    stamp(reason, detail, amount, operationId, effectiveDate, -1);
  }
  void stamp(String reason, String detail, int amount, String operationId, String effectiveDate, int routineSlot) throws Exception {
    LocalDate selected=LocalDate.parse(effectiveDate);
    if(selected.isAfter(LocalDate.now(ZoneId.of("Asia/Seoul")))) throw new Exception("미래 날짜는 선택할 수 없습니다.");
    requireParent();
    int r = round();
    List<String> ids = new ArrayList<>();
    String timestamp = now();
    db.transaction(
        tx -> {
          JSONObject existing = tx.get("logs/" + operationId),
              s = tx.get("meta/state"),
              b = tx.get("boards/" + r);
          List<JSONObject> l = tx.query("logs", "round", r);
          JSONObject check = routineSlot < 0 ? null : tx.get("meta/routine-" + effectiveDate + "-" + routineSlot);
          if (existing != null || check != null) return;
          if (amount < 0 && sum(l) <= 0) return;
          int score = routineSlot < 0 ? amount : routineCount(s, routineSlot);
          if (routineSlot >= 0) tx.set("meta/routine-" + effectiveDate + "-" + routineSlot, obj("routineStatus", "approved", "day", effectiveDate, "slot", routineSlot, "date", timestamp));
          String resolvedReason = routineSlot < 0 ? reason : routineReason(s,routineSlot).optString("name");
          String label = resolvedReason;
          if (score > 0 && resolvedReason.equals(s.optString("dailyBuff"))) {
            score++;
            label = "🌟 [스페셜 미션 달성!] " + resolvedReason;
          }
          int before = streak(l), bonus = amount > 0 ? (before + score) / 5 - before / 5 : 0;
          tx.set(
              "logs/" + operationId,
              obj(
                  "round",
                  r,
                  "date",
                  timestamp,
                  "effectiveDate", effectiveDate,
                  "reason",
                  label,
                  "detail",
                  detail,
                  "executor",
                  actor(),
                  "score",
                  score));
          ids.clear();
          ids.add(operationId);
          for (int j = 0; j < bonus; j++) {
            String id = operationId + "-bonus-" + j;
            tx.set(
                "logs/" + id,
                obj(
                    "round",
                    r,
                    "date",
                    Instant.parse(timestamp).plusMillis(1000L * (j + 1)).toString(),
                    "effectiveDate", effectiveDate,
                    "reason",
                    "🔥 연속 칭찬 " + ((before / 5 + j + 1) * 5) + "회 보너스!",
                    "detail",
                    "대단해요!",
                    "executor",
                    "시스템",
                    "score",
                    1));
            ids.add(id);
          }
          if (score > 0)
            tx.patch("meta/state", obj("lifetimeScore", s.optInt("lifetimeScore") + score));
          JSONArray boxes = array(b, "luckyBoxes");
          if (boxes.length() == 0 && b.optInt("luckyStep") > 0)
            boxes = arr(obj("step", b.optInt("luckyStep"), "text", b.optString("luckyText")));
          for (int j = 0; j < boxes.length(); j++) {
            JSONObject box = boxes.getJSONObject(j);
            int step = box.optInt("step");
            if (step > 0 && sum(l) < step && sum(l) + score + bonus >= step) {
              JSONObject ticket = item(r, "룰렛 추첨권", "랜덤박스");
              put(ticket, "prizesSnapshot", box.optString("text"));
              tx.set("items/" + operationId + "-lucky-" + step, ticket);
            }
          }
        });
    lastStamp = ids;
    complete(r);
    if(amount>0 && splitOverflow(r))selectedRound=0;
  }

  static final String[] ROUTINE_NAMES = {"기상시간 준수", "등교준비시간 준수", "상차리기 및 치우기", "상차리기 및 치우기", "약속시간준수(숙제)", "취침시간 준수", "수학연산 10문제 맞춤", "가족스케줄러 문제 풀기"};
  static final int[] ROUTINE_HOURS = {7,8,8,20,20,22,22,18};
  static String routineKey(String day, int slot) { return "routine-"+day+"-"+slot; }
  static String routineReasonKey(String name) {
    return java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFKC).replaceAll("[\\s()（）·ㆍ_-]+", "").replaceAll("^수학연산10문제맞춤$", "수학10문제맞춤");
  }
  static JSONObject routineReason(JSONObject state,int slot) {
    JSONObject found=null;
    JSONArray reasons=array(state,"praiseReasons");
    for(int i=0;i<reasons.length();i++) {
      JSONObject r=reasons.optJSONObject(i);
      if(r!=null && routineReasonKey(r.optString("name")).equals(routineReasonKey(ROUTINE_NAMES[slot]))) {
        if(found!=null && found.optDouble("count")!=r.optDouble("count"))throw new IllegalArgumentException(ROUTINE_NAMES[slot]+": 같은 사유의 스티커 개수가 서로 다릅니다. 사유 관리에서 확인해주세요.");
        found=r;
      }
    }
    return found==null?obj("name",ROUTINE_NAMES[slot],"count",slot==6?3:1):found;
  }
  static int routineCount(JSONObject state, int slot) {
    double n=routineReason(state,slot).optDouble("count",Double.NaN);
    if(!Double.isFinite(n)||n!=Math.floor(n)||n<1||n>100)throw new IllegalArgumentException(ROUTINE_NAMES[slot]+": 스티커 개수는 1~100개로 설정해주세요.");
    return (int)n;
  }
  List<JSONObject> routinePending = new ArrayList<>();
  static boolean routineAllowed(LocalDate day,int slot) {
    int weekday=day.getDayOfWeek().getValue();
    return !((slot==1 || slot==6 || (slot==4 && day.isBefore(LocalDate.parse("2026-12-09")))) && weekday>=6) && (slot!=7 || !day.isBefore(LocalDate.parse("2026-12-09")));
  }
  static List<JSONObject> dueRoutines(String start, ZonedDateTime now, Set<String> done) {
    List<JSONObject> out=new ArrayList<>();
    for(LocalDate day=LocalDate.parse(start); !day.isAfter(now.toLocalDate()); day=day.plusDays(1))
      for(int slot=0;slot<ROUTINE_NAMES.length;slot++) if(routineAllowed(day,slot) && (slot!=6 || !day.isBefore(LocalDate.parse("2026-11-24"))) && (day.isBefore(now.toLocalDate()) || now.getHour()>=ROUTINE_HOURS[slot]) && !done.contains(routineKey(day.toString(),slot)))
        out.add(obj("day",day.toString(),"slot",slot));
    return out;
  }
  void loadRoutines() throws Exception {
    if(!parent) return;
    db.transaction(tx->{JSONObject state=tx.get("meta/state");if(state.optString("routineStartDate").isEmpty())tx.patch("meta/state",obj("routineStartDate",day(now())));});
    JSONObject state=db.get("meta/state",null);
    Set<String> done=new HashSet<>();
    for(JSONObject record:db.query("meta",null,null,null)) if(record.has("routineStatus"))done.add(record.optString("__id"));
    routinePending=dueRoutines(state.getString("routineStartDate"),ZonedDateTime.now(ZoneId.of("Asia/Seoul")),done);
  }
  void decideRoutine(String date, int slot, boolean approve) throws Exception {
    requireParent();
    if(slot<0 || slot>=ROUTINE_NAMES.length)throw new Exception("잘못된 항목입니다.");
    ZonedDateTime now=ZonedDateTime.now(ZoneId.of("Asia/Seoul"));
    LocalDate d=LocalDate.parse(date);
    if(!routineAllowed(d,slot))throw new Exception("이 항목은 평일에만 확인할 수 있습니다.");
    JSONObject state=db.get("meta/state",null);
    if((slot==6 && date.compareTo("2026-11-24")<0) || date.compareTo(state.optString("routineStartDate",day(now())))<0 || d.atTime(ROUTINE_HOURS[slot],0).isAfter(now.toLocalDateTime()))throw new Exception("아직 확인 시간이 아닙니다.");
    String key=routineKey(date,slot);
    if(approve) {
      int prior=selectedRound;
      try {selectedRound=0;
        List<JSONObject> available=db.query("boards",null,null,null);available.sort(Comparator.comparingInt(x->x.optInt("round")));
        JSONObject active=null;for(JSONObject b:available)if(b.optString("status").equals("진행중")||b.optString("status").equals("완료")){active=b;break;}
        if(active==null && !available.isEmpty())active=available.get(available.size()-1);
        if(active==null)throw new Exception("스티커판이 없습니다.");board=active;
        stamp(ROUTINE_NAMES[slot],"정기 칭찬 확인 · "+ROUTINE_HOURS[slot]+":00",1,key,date,slot);}
      finally {selectedRound=prior;}
    } else db.transaction(tx->{if(tx.get("meta/"+key)==null)tx.set("meta/"+key,obj("routineStatus","skipped","day",date,"slot",slot,"date",now()));});
  }

  static int stickerRewardCount(JSONObject item) {
    if(item==null || !item.optString("type").equals("랜덤박스"))return 0;
    java.util.regex.Matcher m=java.util.regex.Pattern.compile("^(?:칭찬)?스티커([1-9]\\d{0,2})(?:장|개)(?:찍어주기|찍기|추가|지급)?$").matcher(item.optString("name").replaceAll("\\s+",""));
    return m.matches()?Integer.parseInt(m.group(1)):0;
  }

  static int notificationStickerCount(JSONObject n){
    if(n==null||!n.optString("kind").equals("item_use"))return 0;
    return stickerRewardCount(obj("type","랜덤박스","name",n.optString("text").replaceFirst("^🎒 사용:\\s*","")));
  }

  String notificationItemId(JSONObject n,String notificationId)throws Exception{
    if(!n.optString("itemId").isEmpty())return n.optString("itemId");
    if(notificationId.startsWith("use-"))return notificationId.substring(4);
    List<JSONObject>matches=new ArrayList<>();
    for(JSONObject item:db.query("items","status","사용 후",null)){
      if(stickerRewardCount(item)==0||!n.optString("text").equals("🎒 사용: "+item.optString("name")))continue;
      try{long delta=Instant.parse(n.optString("date")).toEpochMilli()-Instant.parse(item.optString("usedDate")).toEpochMilli();if(delta>=0&&delta<=10000)matches.add(item);}catch(java.time.format.DateTimeParseException ignored){}
    }
    if(matches.size()!=1)throw new Exception("이 알림의 원본 보상을 하나로 확인할 수 없어 지급하지 않았습니다. 사용 내역을 확인해주세요.");
    return matches.get(0).optString("__id");
  }

  void acknowledgeNotification(String notificationId)throws Exception{
    requireParent();String path="notifications/"+notificationId;
    JSONObject first=db.get(path,null);
    if(first==null||!first.optString("status").equals("대기 중"))return;
    if(notificationStickerCount(first)==0){
      db.transaction(tx->{JSONObject n=tx.get(path);if(n!=null&&n.optString("status").equals("대기 중"))tx.patch(path,obj("status","확인함"));});return;
    }
    String itemId=notificationItemId(first,notificationId),itemPath="items/"+itemId,logPath="logs/sticker-reward-"+itemId;
    int[]granted={0};
    db.transaction(tx->{
      JSONObject n=tx.get(path),item=tx.get(itemPath),prior=tx.get(logPath);
      if(n==null||!n.optString("status").equals("대기 중"))return;
      if(item==null||!item.optString("status").equals("사용 후"))throw new Exception("사용된 원본 보상을 확인할 수 없습니다.");
      int count=stickerRewardCount(item);if(count==0)throw new Exception("스티커 지급 보상이 아닙니다.");
      if(prior!=null||!item.optString("stickerGrantLogId").isEmpty()){tx.patch(path,obj("status","확인함","itemId",itemId));return;}
      List<JSONObject>all=tx.query("boards",null,null);all.sort(Comparator.comparingInt(b->b.optInt("round")));JSONObject board=null;
      for(JSONObject b:all)if(b.optString("status").equals("진행중")||b.optString("status").equals("완료")){board=b;break;}
      if(board==null)throw new Exception("진행 중인 스티커판을 먼저 만들어주세요. 보상은 확인 대기로 유지됩니다.");
      int round=board.optInt("round");List<JSONObject>logs=tx.query("logs","round",round);int before=sum(logs);String date=now();granted[0]=round;
      tx.set(logPath,obj("round",round,"date",date,"reason","🎁 랜덤박스 스티커 "+count+"장","detail","부모님 확인으로 지급","executor","시스템","score",count,"rewardSource","random-box-stickers","sourceItemId",itemId));
      tx.patch(itemPath,obj("stickerApprovalStatus","지급 완료","stickerGrantLogId","sticker-reward-"+itemId,"stickerGrantedRound",round,"stickerApprovedAt",date));
      tx.patch(path,obj("status","확인함","itemId",itemId,"stickerCount",count,"stickerGrantedRound",round,"confirmedAt",date));
      tx.patch(board.optString("__path"),obj("stickerRewardRevision",board.optInt("stickerRewardRevision")+1));
      JSONArray boxes=array(board,"luckyBoxes");if(boxes.length()==0&&board.optInt("luckyStep")>0)boxes=arr(obj("step",board.optInt("luckyStep"),"text",board.optString("luckyText")));
      for(int k=0;k<boxes.length();k++){JSONObject box=boxes.getJSONObject(k);int step=box.optInt("step");if(step>0&&before<step&&before+count>=step){JSONObject ticket=item(round,"룰렛 추첨권","랜덤박스");put(ticket,"prizesSnapshot",box.optString("text"));tx.set("items/sticker-reward-"+itemId+"-lucky-"+step,ticket);}}
    });
    if(granted[0]>0)complete(granted[0]);
  }


  static int parentGameMinutes(JSONObject item) {
    if (item == null) return 0;
    java.util.regex.Matcher m = java.util.regex.Pattern.compile("게임(?:시간)?\\s*([1-9]\\d*)\\s*분").matcher(item.optString("name"));
    if (!m.find()) return 0;
    try { return Integer.parseInt(m.group(1)); } catch (NumberFormatException e) { return 0; }
  }

  static String gameName(String name, int minutes) {
    return name.replaceFirst("(게임\\s*)[1-9]\\d*(\\s*분)", "$1" + minutes + "$2");
  }

  void parentUseGame(String id, int minutes) throws Exception { parentUseGame(id, minutes, ""); }

  void parentUseGame(String id, int minutes, String reason) throws Exception {
    requireParent();
    if (minutes < 1) throw new Exception("사용할 시간을 정수로 입력해주세요.");
    String path = "items/" + id;
    db.transaction(tx -> {
      JSONObject it = tx.get(path);
      if (it == null) throw new Exception("보상을 찾지 못했습니다.");
      if (!it.optString("status").equals("사용 전")) throw new Exception("이미 사용 처리된 보상입니다. 새로고침해주세요.");
      int max = parentGameMinutes(it);
      if (max == 0 || minutes > max) throw new Exception("보관함의 남은 게임 시간을 확인해주세요.");
      if(it.optString("type").equals("랜덤박스")) {
        JSONObject prior=tx.get("items/game-coupon-"+id);
        if(prior==null){JSONObject reward=item(it.optInt("round"),"게임 "+max+"분","보상");put(reward,"gameMinutes",max);put(reward,"sourceGameCoupon",id);tx.set("items/game-coupon-"+id,reward);}
        tx.patch(path,obj("status","사용 후","usedDate",now(),"usedByRole","parent","useReason",reason.trim(),"parentUseNoticeStatus","대기 중","parentUseNoticeText","부모님이 게임 "+max+"분 쿠폰을 게임시간 보상으로 교환했어요.","gameRewardId","game-coupon-"+id));return;
      }
      if (minutes < max) {
        JSONObject remaining = new JSONObject(it.toString());
        for (String key : new String[]{"__id", "__path", "useReason", "usedByRole", "parentUseNoticeStatus", "parentUseNoticeText", "parentUseNoticeConfirmedAt"}) remaining.remove(key);
        put(remaining, "name", gameName(it.optString("name"), max - minutes));
        put(remaining, "status", "사용 전");
        put(remaining, "usedDate", "");
        put(remaining, "gameMinutes", max - minutes);
        tx.set("items/parent-remainder-" + id, remaining);
      }
      tx.patch(path, obj(
          "name", gameName(it.optString("name"), minutes),
          "status", "사용 후", "usedDate", now(), "gameMinutes", minutes,
          "usedByRole", "parent", "useReason", reason.trim(), "parentUseNoticeStatus", "대기 중",
          "parentUseNoticeText", "부모님이 게임 " + minutes + "분을 사용 처리했어요. 이 보상의 남은 시간은 " + (max - minutes) + "분이에요." + (reason.trim().isEmpty() ? "" : "\n사유: " + reason.trim())));
    });
  }

  void parentUseReward(String id, String reason) throws Exception {
    requireParent();
    db.transaction(tx -> {
      JSONObject it = tx.get("items/" + id);
      if (it == null || !it.optString("status").equals("사용 전")) throw new Exception("이미 사용되었거나 없는 보상입니다.");
      if (it.optString("name").equals("룰렛 추첨권") || parentGameMinutes(it)>0) throw new Exception("전용 사용 버튼을 이용해주세요.");
      JSONObject prior = retry(it) ? tx.get("items/retry_" + id) : null;
      String date = now(); int count = stickerRewardCount(it);
      JSONObject update = obj("status","사용 후","usedDate",date,"usedByRole","parent","useReason",reason.trim(),"parentUseNoticeStatus","대기 중","parentUseNoticeText","부모님이 " + it.optString("name") + "을 사용 처리했어요." + (reason.trim().isEmpty() ? "" : "\n사유: " + reason.trim()));
      if (retry(it)) {
        if(prior==null){JSONObject ticket=item(it.optInt("round"),"룰렛 추첨권","랜덤박스");put(ticket,"prizesSnapshot",it.optString("prizesSnapshot"));put(ticket,"sourceRetryItemId",id);tx.set("items/retry_"+id,ticket);}
        put(update,"replacementTicketId","retry_"+id);
      }
      if(count>0){
        put(update,"stickerApprovalStatus","대기 중");put(update,"stickerCount",count);
        tx.set("notifications/use-"+id,obj("kind","item_use","text","🎒 사용: "+it.optString("name"),"itemId",id,"stickerCount",count,"childName","부모님","date",date,"status","대기 중"));
      }
      tx.patch("items/"+id,update);
    });
  }

  void dismissChildGameNotices(List<String> itemIds) throws Exception {
    if (parent) throw new Exception("자녀 화면에서만 확인할 수 있습니다.");
    for (String id : new LinkedHashSet<>(itemIds)) {
      String path = "items/" + id;
      db.transaction(tx -> {
        JSONObject it = tx.get(path);
        if (it != null && it.optString("usedByRole").equals("parent") && it.optString("parentUseNoticeStatus").equals("대기 중"))
          tx.patch(path, obj("parentUseNoticeStatus", "확인함", "parentUseNoticeConfirmedAt", now()));
      });
    }
  }

  void use(String id, int amount, int max) throws Exception {
    if (parent) throw new Exception("자녀 화면에서 사용할 수 있습니다.");
    String remainder = id + "-remainder", notification = "use-" + id;
    db.transaction(
        tx -> {
          JSONObject it = tx.get("items/" + id), ticket = tx.get("items/retry_" + id), gameReward=tx.get("items/game-coupon-" + id);
          if (it == null || !it.optString("status").equals("사용 전")) return;
          String name = it.optString("name");
          int stickerCount=stickerRewardCount(it);
          JSONObject update = obj("status", "사용 후", "usedDate", now());
          if(stickerCount>0){put(update,"stickerApprovalStatus","대기 중");put(update,"stickerCount",stickerCount);}
          if(it.optString("type").equals("랜덤박스") && parentGameMinutes(it)>0){int minutes=parentGameMinutes(it);if(gameReward==null){JSONObject reward=item(it.optInt("round"),"게임 "+minutes+"분","보상");put(reward,"gameMinutes",minutes);put(reward,"sourceGameCoupon",id);tx.set("items/game-coupon-"+id,reward);}put(update,"gameRewardId","game-coupon-"+id);}
          else if (retry(it)) {
            if (ticket == null) {
              JSONObject t = item(it.optInt("round"), "룰렛 추첨권", "랜덤박스");
              put(t, "prizesSnapshot", it.optString("prizesSnapshot"));
              put(t, "sourceRetryItemId", id);
              tx.set("items/retry_" + id, t);
            }
            put(update, "replacementTicketId", "retry_" + id);
          } else if (stickerCount==0 && amount > 0 && max > 0) {
            if (amount > max) throw new Exception("사용량이 남은 양보다 많습니다.");
            put(update, "name", name.replaceFirst(String.valueOf(max), String.valueOf(amount)));
            if (it.optBoolean("gameRollover")) put(update, "gameMinutes", amount);
            if (amount < max) {
              JSONObject rem =
                  item(
                      it.optInt("round"),
                      name.replaceFirst(String.valueOf(max), String.valueOf(max - amount)),
                      it.optString("type", "랜덤박스"));
              put(rem, "obtainedDate", it.optString("obtainedDate"));
              if (it.optBoolean("gameRollover") || name.contains("이월")) {
                put(rem, "gameRollover", true);
                put(rem, "gameSettlementDate", it.optString("gameSettlementDate"));
                put(rem, "gameMinutes", max - amount);
              }
              tx.set("items/" + remainder, rem);
            }
          }
          tx.patch("items/" + id, update);
          tx.set(
              "notifications/" + notification,
              obj(
                  "kind",
                  "item_use",
                  "text",
                  "🎒 사용: " + name + (retry(it) ? " → 룰렛 추첨권 1장 지급" : ""),
                  "itemId",id,"stickerCount",stickerCount,
                  "childName",
                  actor(),
                  "date",
                  now(),
                  "status",
                  "대기 중"));
        });
  }

  void win(String id, String prize) throws Exception {
    if (parent) throw new Exception("자녀 화면에서 추첨해주세요.");
    db.transaction(
        tx -> {
          JSONObject t = tx.get("items/" + id);
          if (t == null || !t.optString("status").equals("사용 전"))
            throw new Exception("이미 사용된 추첨권입니다. 새로고침해주세요.");
          tx.patch("items/" + id, obj("status", "사용 후", "usedDate", now()));
          JSONObject p = item(t.optInt("round"), prize, "랜덤박스");
          put(p, "prizesSnapshot", t.optString("prizesSnapshot"));
          put(p, "sourceTicketId", id);
          tx.set("items/prize-" + id, p);
          tx.set(
              "notifications/win-" + id,
              obj(
                  "kind",
                  "roulette",
                  "text",
                  "🎰 룰렛 당첨: " + prize,
                  "childName",
                  actor(),
                  "date",
                  now(),
                  "status",
                  "대기 중"));
        });
  }

  void addReason(boolean penalty, String name, int count) throws Exception {
    requireParent();
    if (name.trim().isEmpty() || count < 1 || count > 100) throw new Exception("사유와 개수(1~100)를 확인해주세요.");
    db.transaction(tx -> {
      JSONObject fresh = tx.get("meta/state");
      String key = penalty ? "penaltyReasons" : "praiseReasons";
      JSONArray list = new JSONArray(array(fresh, key).toString());
      for (int i = 0; i < list.length(); i++) {
        String existing = penalty ? list.optString(i) : list.optJSONObject(i).optString("name");
        if (existing.equals(name.trim())) throw new Exception("이미 등록된 사유입니다.");
      }
      list.put(penalty ? name.trim() : obj("name", name.trim(), "count", count));
      tx.patch("meta/state", obj(key, list));
    });
  }

  void patch(String path, JSONObject changes) throws Exception {
    db.transaction(
        tx -> {
          JSONObject old = tx.get(path);
          if (old == null) throw new Exception("항목을 찾지 못했습니다.");
          tx.patch(path, changes);
        });
  }

  void add(String collection, JSONObject data, String id) throws Exception {
    db.transaction(
        tx -> {
          if (tx.get(collection + "/" + id) == null) tx.set(collection + "/" + id, data);
        });
  }

  void editLog(String id, String reason, String detail, int score, boolean remove)
      throws Exception {
    requireParent();
    db.transaction(
        tx -> {
          JSONObject log = tx.get("logs/" + id), s = tx.get("meta/state");
          if (log == null) return;
          int
              before =
                  !log.optString("executor").equals("시스템") ? Math.max(0, log.optInt("score")) : 0,
              after = !log.optString("executor").equals("시스템") && !remove ? Math.max(0, score) : 0;
          if (remove) tx.remove("logs/" + id);
          else tx.patch("logs/" + id, obj("reason", reason, "detail", detail, "score", score));
          if (before != after)
            tx.patch(
                "meta/state", obj("lifetimeScore", s.optInt("lifetimeScore") + after - before));
        });
  }

  void undo() throws Exception {
    requireParent();
    List<String> ids = new ArrayList<>(lastStamp);
    db.transaction(
        tx -> {
          JSONObject s = tx.get("meta/state");
          List<JSONObject> found = new ArrayList<>();
          int delta = 0;
          for (String id : ids) {
            JSONObject l = tx.get("logs/" + id);
            if (l != null) {
              found.add(l);
              if (!l.optString("executor").equals("시스템")) delta += Math.max(0, l.optInt("score"));
            }
          }
          for (JSONObject l : found) tx.remove(l.optString("__path"));
          if (delta != 0)
            tx.patch("meta/state", obj("lifetimeScore", s.optInt("lifetimeScore") - delta));
        });
    lastStamp.clear();
  }

  void recover(String op) throws Exception {
    requireParent();
    int r = round();
    db.transaction(
        tx -> {
          JSONObject prior = tx.get("logs/" + op);
          List<JSONObject> l = tx.query("logs", "round", r);
          if (prior != null) return;
          sortDate(l, "date", true);
          JSONObject target = null;
          for (JSONObject x : l)
            if (x.optInt("score") < 0) {
              target = x;
              break;
            }
          if (target == null) throw new Exception("만회할 차감 내역이 없습니다.");
          tx.patch(
              target.optString("__path"),
              obj("reason", target.optString("reason") + " (만회 완료 ↩️)", "score", 0));
          tx.set(
              "logs/" + op,
              obj(
                  "round",
                  r,
                  "date",
                  now(),
                  "reason",
                  "✨ 만회하기 성공!",
                  "detail",
                  "실수를 멋지게 바로잡았어요!",
                  "executor",
                  "시스템",
                  "score",
                  1));
        });
    complete(r);
  }

  void rollover(String date, int minutes) throws Exception {
    requireParent();
    LocalDate d = LocalDate.parse(date);
    if (d.isAfter(LocalDate.now(ZoneId.of("Asia/Seoul"))))
      throw new Exception("미래 날짜는 이월할 수 없습니다.");
    if (d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY)
      throw new Exception("토요일 또는 일요일만 선택해주세요.");
    if (minutes < 1 || minutes > 60) throw new Exception("1~60분을 입력해주세요.");
    int r = round();
    String newId = id();
    db.transaction(
        tx -> {
          JSONObject old = tx.get("gameSettlements/" + date);
          List<JSONObject> related = tx.query("items", "gameSettlementDate", date);
          if (old != null && !old.optString("itemId").isEmpty() && !old.isNull("itemId")) {
            boolean found = false;
            for (JSONObject i : related)
              found |= i.optString("__id").equals(old.optString("itemId"));
            if (!found) {
              JSONObject x = tx.get("items/" + old.optString("itemId"));
              if (x != null) related.add(x);
            }
          }
          int used = 0;
          for (JSONObject i : related)
            if (i.optString("status").equals("사용 후")) used += gameMinutes(i);
          if (minutes < used) throw new Exception("이미 " + used + "분을 사용했습니다. 그보다 작게 수정할 수 없습니다.");
          for (JSONObject i : related)
            if (i.optString("status").equals("사용 전")) tx.remove(i.optString("__path"));
          int remaining = minutes - used;
          if (remaining > 0) {
            JSONObject i = item(r, "게임 " + remaining + "분 (이월)", "보상");
            put(i, "gameRollover", true);
            put(i, "gameSettlementDate", date);
            put(i, "gameMinutes", remaining);
            tx.set("items/" + newId, i);
          }
          tx.set(
              "gameSettlements/" + date,
              obj(
                  "date",
                  date,
                  "unusedMinutes",
                  minutes,
                  "bankedMinutes",
                  minutes,
                  "usedFromBankedMinutes",
                  used,
                  "remainingBankedMinutes",
                  remaining,
                  "itemId",
                  remaining > 0 ? newId : null,
                  "settledAt",
                  now()));
        });
  }

  static int gameMinutes(JSONObject i) {
    if (i.has("gameMinutes")) return i.optInt("gameMinutes");
    java.util.regex.Matcher m =
        java.util.regex.Pattern.compile("게임\\s*(\\d+)\\s*분.*이월").matcher(i.optString("name"));
    return m.find() ? Integer.parseInt(m.group(1)) : 0;
  }

  void newBoard(int target, String reward) throws Exception {
    requireParent();
    if (target < 1 || target > 1000 || reward.trim().isEmpty())
      throw new Exception("목표(1~1000)와 보상을 확인해주세요.");
    for (JSONObject b : boards)
      if (b.optString("status").equals("진행중") || b.optString("status").equals("완료"))
        complete(b.optInt("round"));
    final int[] created = {0};
    db.transaction(
        tx -> {
          List<JSONObject> all = tx.query("boards", null, null);
          int max = 0;
          for (JSONObject b : all) max = Math.max(max, b.optInt("round"));
          for (JSONObject b : all)
            if (b.optString("status").equals("진행중") || b.optString("status").equals("완료"))
              tx.patch(b.optString("__path"), obj("status", "보상 수령 완료"));
          created[0] = max + 1;
          tx.set(
              "boards/" + created[0],
              obj(
                  "round",
                  created[0],
                  "targetScore",
                  target,
                  "reward",
                  reward,
                  "theme",
                  "rivals",
                  "status",
                  "진행중",
                  "luckyBoxes",
                  new JSONArray()));
        });
    selectedRound = created[0];
  }

  void dismissNotifications(List<String> notificationIds) throws Exception {
    requireParent();
    for(String id:new LinkedHashSet<>(notificationIds))acknowledgeNotification(id);
  }

  void password(String old, String value) throws Exception {
    requireParent();
    if (value.length() < 4) throw new Exception("4자리 이상 입력해주세요.");
    db.transaction(
        tx -> {
          JSONObject s = tx.get("meta/state");
          if (!s.optString("parentPassword", "12345").equals(old))
            throw new Exception("현재 비밀번호가 틀렸습니다.");
          tx.patch("meta/state", obj("parentPassword", value));
        });
  }

  void backfill() throws Exception {
    requireParent();
    for (JSONObject candidate : db.query("boards", null, null, null)) {
      if (candidate.has("daysTaken") || candidate.optString("status").equals("진행중")) continue;
      int round = candidate.optInt("round");
      db.transaction(
          tx -> {
            JSONObject board = tx.get("boards/" + round);
            List<JSONObject> logs = tx.query("logs", "round", round);
            if (board == null || board.has("daysTaken")) return;
            String first = null, last = null;
            for (JSONObject l : logs) {
              String date = day(l.optString("date"));
              if (first == null || date.compareTo(first) < 0) first = date;
              if (last == null || date.compareTo(last) > 0) last = date;
            }
            if (first != null)
              tx.patch(
                  "boards/" + round,
                  obj(
                      "daysTaken",
                      java.time.temporal.ChronoUnit.DAYS.between(
                              LocalDate.parse(first), LocalDate.parse(last))
                          + 1,
                      "firstLogDate",
                      first));
          });
    }
  }

  void repairBonuses() throws Exception {
    requireParent();
    int r = round();
    db.transaction(
        tx -> {
          List<JSONObject> logs = tx.query("logs", "round", r);
          JSONObject state = tx.get("meta/state");
          sortDate(logs, "date", false);
          Set<Integer> existing = new HashSet<>();
          java.util.regex.Pattern pattern = java.util.regex.Pattern.compile("연속 칭찬 (\\d+)회 보너스");
          for (JSONObject l : logs) {
            java.util.regex.Matcher m = pattern.matcher(l.optString("reason"));
            if (l.optString("executor").equals("시스템") && m.find())
              existing.add(Integer.parseInt(m.group(1)));
          }
          int streak = 0, added = 0;
          for (JSONObject l : logs) {
            if (l.optString("executor").equals("시스템")) continue;
            int s = l.optInt("score");
            if (s <= 0) {
              streak = 0;
              continue;
            }
            int before = streak;
            streak += s;
            for (int n = (before / 5 + 1) * 5; n <= streak; n += 5)
              if (!existing.contains(n)) {
                existing.add(n);
                added++;
                tx.set(
                    "logs/repair-" + r + "-" + n,
                    obj(
                        "round",
                        r,
                        "date",
                        Instant.parse(l.optString("date")).plusMillis(500).toString(),
                        "reason",
                        "🔥 연속 칭찬 " + n + "회 보너스!",
                        "detail",
                        "대단해요! (보정)",
                        "executor",
                        "시스템",
                        "score",
                        1));
              }
          }
          if (added > 0)
            tx.patch("meta/state", obj("lifetimeScore", state.optInt("lifetimeScore") + added));
        });
    complete(r);
  }

  static final String[] TITLES = {
    "신입 라이벌 🌱",
    "유망주 🌟",
    "베테랑 ⚔️",
    "엘리트 🏅",
    "마스터 👑",
    "전설의 라이벌 🔥",
    "월드 챔피언 🏆",
    "이전 장수 🗡️",
    "왕쌍 장수 🗡️",
    "화웅 장수 🗡️",
    "관평 장수 🗡️",
    "마대 장수 🗡️",
    "조홍 장수 🗡️",
    "조인 장수 🗡️",
    "능통 장수 🗡️",
    "주태 장수 🗡️",
    "우금 장수 🗡️",
    "악진 맹장 🛡️",
    "하후연 맹장 🛡️",
    "위연 맹장 🛡️",
    "손책 맹장 🛡️",
    "하후돈 맹장 🛡️",
    "장합 맹장 🛡️",
    "서황 맹장 🛡️",
    "안량 맹장 🛡️",
    "문추 맹장 🛡️",
    "감녕 맹장 🛡️",
    "태사자 용장 ⚔️",
    "방덕 용장 ⚔️",
    "황충 용장 ⚔️",
    "허저 용장 ⚔️",
    "전위 용장 ⚔️",
    "조운 대장군 🔥⚔️",
    "마초 대장군 🔥⚔️",
    "장비 대장군 🔥⚔️",
    "관우 대장군 🔥⚔️",
    "여포 - 최강 무신 🐉👑"
  };

  String title() {
    return TITLES[
        Math.min(TITLES.length - 1, Math.max(0, (state.optInt("lifetimeScore") - 1) / 50))];
  }

  static List<JSONObject> prizes(String text) throws Exception {
    List<JSONObject> p = new ArrayList<>();
    try {
      JSONArray a = new JSONArray(text);
      for (int i = 0; i < a.length(); i++) {
        Object v = a.get(i);
        p.add(
            v instanceof JSONObject
                ? (JSONObject) v
                : obj("name", String.valueOf(v), "ratio", null));
      }
    } catch (Exception e) {
      if (!text.isEmpty()) p.add(obj("name", text, "ratio", null));
    }
    if (p.isEmpty()) {
      p.add(obj("name", "꽝", "ratio", null));
      p.add(obj("name", "다시 뽑기", "ratio", null));
    }
    double specified = 0;
    int blank = 0;
    for (JSONObject v : p) {
      if (v.isNull("ratio") || !v.has("ratio")) blank++;
      else specified += v.optDouble("ratio", 0);
    }
    double total = 0;
    for (JSONObject v : p) {
      double w =
          specified <= 0
              ? 1.0 / p.size()
              : specified >= 100
                  ? (v.isNull("ratio") ? 0 : v.optDouble("ratio", 0) / specified)
                  : v.isNull("ratio")
                      ? (blank > 0 ? (100 - specified) / 100 / blank : 0)
                      : v.optDouble("ratio", 0) / 100;
      put(v, "weight", w);
      total += w;
    }
    for (JSONObject v : p) put(v, "weight", total > 0 ? v.optDouble("weight") / total : 0);
    return p;
  }
}
