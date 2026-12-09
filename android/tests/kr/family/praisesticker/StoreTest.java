package kr.family.praisesticker;

import static kr.family.praisesticker.Cloud.*;

import java.util.*;
import org.json.*;

public class StoreTest {
  static int checks = 0;

  static void check(boolean ok, String name) {
    if (!ok) throw new AssertionError(name);
    checks++;
  }

  static class Fake extends Cloud {
    Map<String, JSONObject> docs = new LinkedHashMap<>();
    boolean failCommit = false, abortOnce = false;
    Map<String, String> versions = new HashMap<>();
    int revision = 0;

    Fake() {
      super(null);
    }

    void seed(String p, JSONObject o) {
      docs.put(p, o);
      versions.put(p, String.valueOf(++revision));
    }

    JSONObject raw(String path) throws Exception {
      return obj(
          "name",
          ROOT + path,
          "fields",
          encodeFields(docs.get(path)),
          "updateTime",
          versions.get(path));
    }

    @Override
    Object request(String suffix, Object body) throws Exception {
      JSONObject b = (JSONObject) body;
      if (suffix.equals(":beginTransaction")) return obj("transaction", "test");
      if (suffix.equals(":rollback")) return obj();
      if (suffix.equals(":runQuery")) {
        JSONObject q = b.getJSONObject("structuredQuery");
        String collection = q.getJSONArray("from").getJSONObject(0).getString("collectionId");
        JSONObject where = q.optJSONObject("where");
        JSONArray a = new JSONArray();
        for (String path : docs.keySet()) {
          if (!path.startsWith(collection + "/")) continue;
          if (where != null) {
            JSONObject filter = where.getJSONObject("fieldFilter");
            String field = filter.getJSONObject("field").getString("fieldPath");
            Object value = decode(filter.getJSONObject("value"));
            if (!String.valueOf(value).equals(String.valueOf(docs.get(path).opt(field)))) continue;
          }
          a.put(obj("document", raw(path)));
        }
        return a;
      }
      if (suffix.equals(":commit")) {
        if (failCommit) throw new java.io.IOException("network failure");
        if (abortOnce) {
          abortOnce = false;
          throw new ApiError(409, "ABORTED", "conflict");
        }
        Map<String, JSONObject> next = new LinkedHashMap<>();
        for (String k : docs.keySet()) next.put(k, new JSONObject(docs.get(k).toString()));
        JSONArray writes = b.getJSONArray("writes");
        for (int i = 0; i < writes.length(); i++) {
          JSONObject w = writes.getJSONObject(i);
          String path =
              (w.has("update")
                      ? w.getJSONObject("update").getString("name")
                      : w.has("delete") ? w.getString("delete") : w.getString("verify"))
                  .substring(ROOT.length());
          JSONObject cond = w.getJSONObject("currentDocument");
          if (cond.has("exists") && cond.getBoolean("exists") != docs.containsKey(path))
            throw new ApiError(400, "FAILED_PRECONDITION", "existence changed");
          if (cond.has("updateTime") && !cond.getString("updateTime").equals(versions.get(path)))
            throw new ApiError(400, "FAILED_PRECONDITION", "version changed");
        }

        for (int i = 0; i < writes.length(); i++) {
          JSONObject w = writes.getJSONObject(i);
          if (w.has("verify")) continue;
          if (w.has("delete")) {
            next.remove(w.getString("delete").substring(ROOT.length()));
            continue;
          }
          JSONObject up = w.getJSONObject("update");
          String path = up.getString("name").substring(ROOT.length());
          JSONObject data = decodeFields(up.getJSONObject("fields"));
          if (w.has("updateMask")) {
            JSONObject old = next.get(path);
            if (old == null) throw new AssertionError("patch nonexistent " + path);
            for (Iterator<String> it = data.keys(); it.hasNext(); ) {
              String k = it.next();
              old.put(k, data.get(k));
            }
          } else next.put(path, data);
        }
        docs = next;
        for (int i = 0; i < writes.length(); i++) {
          JSONObject w = writes.getJSONObject(i);
          if (w.has("verify")) continue;
          String path =
              (w.has("update")
                      ? w.getJSONObject("update").getString("name")
                      : w.getString("delete"))
                  .substring(ROOT.length());
          if (w.has("delete")) versions.remove(path);
          else versions.put(path, String.valueOf(++revision));
        }
        return obj();
      }
      String path = suffix.split("\\?")[0];
      if (!docs.containsKey(path)) throw new ApiError(404, "NOT_FOUND", "missing");
      return raw(path);
    }
  }

  static Store fixture(Fake db) throws Exception {
    Store s = new Store(db);
    db.seed(
        "meta/state",
        obj(
            "lifetimeScore",
            0,
            "praiseReasons",
            arr(obj("name", "숙제", "count", 3)),
            "penaltyReasons",
            arr("약속"),
            "dailyBuff",
            ""));
    db.seed(
        "boards/25",
        obj(
            "round",
            25,
            "targetScore",
            30,
            "reward",
            "게임 30분",
            "status",
            "진행중",
            "theme",
            "rivals",
            "luckyBoxes",
            arr(obj("step", 5, "text", "[\"룰렛 다시돌리기\",\"게임 10분\"]"))));
    s.load();
    return s;
  }

  public static void main(String[] args) throws Exception {
    Fake db = new Fake();
    Store s = fixture(db);
    db.seed("items/retry", Store.item(25, "룰렛 다시돌리기", "랜덤박스"));
    put(db.docs.get("items/retry"), "prizesSnapshot", "[\"A\",\"B\"]");
    db.failCommit = true;
    try {
      s.use("retry", 0, 0);
      throw new AssertionError();
    } catch (java.io.IOException expected) {
    }
    check(
        db.docs.get("items/retry").optString("status").equals("사용 전"),
        "failed exchange keeps source");
    check(!db.docs.containsKey("items/retry_retry"), "failed exchange grants nothing");
    db.failCommit = false;
    db.abortOnce = true;
    s.use("retry", 0, 0);
    check(
        db.docs.get("items/retry_retry").optString("status").equals("사용 전"),
        "retry ticket granted after transaction conflict");
    check(
        db.docs.get("items/retry_retry").optString("prizesSnapshot").equals("[\"A\",\"B\"]"),
        "snapshot preserved");
    int count = db.docs.size();
    s.use("retry", 0, 0);
    check(db.docs.size() == count, "duplicate use is no-op");
    s.win("retry_retry", "룰렛 다시돌리기");
    check(
        db.docs.get("items/prize-retry_retry").optString("sourceTicketId").equals("retry_retry"),
        "roulette linked to source");
    count = db.docs.size();
    try {
      s.win("retry_retry", "different");
      throw new AssertionError();
    } catch (Exception expected) {
    }
    check(db.docs.size() == count, "roulette cannot award twice");
    JSONObject game = Store.item(25, "게임 60분 (이월)", "보상");
    put(game, "gameRollover", true);
    put(game, "gameMinutes", 60);
    put(game, "gameSettlementDate", "2026-10-04");
    db.seed("items/game", game);
    s.use("game", 20, 60);
    check(db.docs.get("items/game").optInt("gameMinutes") == 20, "used portion is 20");
    check(
        db.docs.get("items/game-remainder").optInt("gameMinutes") == 40, "remaining portion is 40");
    s.parent = true;
    int before = db.docs.size();
    try {
      s.rollover("2026-10-04", 10);
      throw new AssertionError();
    } catch (Exception expected) {
    }
    check(
        db.docs.size() == before && db.docs.get("items/game-remainder").optInt("gameMinutes") == 40,
        "invalid rollover cannot delete remaining balance");
    s.rollover("2026-10-04", 50);
    check(
        db.docs.get("gameSettlements/2026-10-04").optInt("remainingBankedMinutes") == 30,
        "rollover subtracts previously used amount");
    db = new Fake();
    s = fixture(db);
    s.parent = true;
    s.stamp("숙제", "", 3, "op1");
    s.stamp("숙제", "", 3, "op2");
    check(db.docs.get("logs/op2-bonus-0").optInt("score") == 1, "5 filled cells award bonus");
    check(
        db.docs.get("meta/state").optInt("lifetimeScore") == 6,
        "lifetime excludes automatic streak bonus");
    check(db.docs.containsKey("items/op2-lucky-5"), "threshold ticket awarded");
    count = db.docs.size();
    s.stamp("숙제", "", 3, "op2");
    check(db.docs.size() == count, "same operation cannot stamp twice");
    s.stamp("숙제", "", 23, "op3");
    check(db.docs.get("boards/25").optString("status").equals("보상 수령 완료"), "completion state set");
    check(db.docs.containsKey("items/board-completion-25"), "completion reward generated");
    count = db.docs.size();
    s.complete(25);
    check(db.docs.size() == count, "completion idempotent");
    List<JSONObject> p =
        Store.prizes("[{\"name\":\"A\",\"ratio\":10},{\"name\":\"B\",\"ratio\":null}]");
    check(
        Math.abs(p.get(0).optDouble("weight") - .1) < 1e-8
            && Math.abs(p.get(1).optDouble("weight") - .9) < 1e-8,
        "weighted probability remainder");
    for (String name : new String[] {"룰렛 다시돌리기", "룰렛 다시 돌리기", "다시 뽑기"})
      check(Store.retry(Store.item(25, name, "랜덤박스")), "retry alias " + name);
    check(!Store.completion(game), "rollover not mistaken for completion reward");
    JSONObject roundtrip =
        obj("number", 4, "boolean", true, "nested", obj("x", arr("y", null, 2.5)));
    check(
        decodeFields(encodeFields(roundtrip)).getJSONObject("nested").getJSONArray("x").length()
            == 3,
        "Firestore codec roundtrip");
    Cloud.Tx guarded = db.new Tx("test");
    guarded.get("meta/state");
    guarded.patch("meta/state", obj("dailyBuff", "new"));
    JSONArray stale = db.guardedWrites(guarded);
    db.seed("meta/state", obj("lifetimeScore", 777, "dailyBuff", "external"));
    try {
      db.request(":commit", obj("writes", stale));
      throw new AssertionError("stale overwrite accepted");
    } catch (Cloud.ApiError expected) {
    }
    check(
        db.docs.get("meta/state").optInt("lifetimeScore") == 777,
        "concurrent external change preserved by precondition");
    db = new Fake(); s = fixture(db);
    db.seed("items/stickers", Store.item(24, "칭찬스티커 3개 찍어주기", "랜덤박스"));
    s.use("stickers", 1, 3);
    check(!db.docs.containsKey("logs/sticker-reward-stickers"), "child use waits for parent");
    check(!db.docs.containsKey("items/stickers-remainder"), "sticker reward cannot be split");
    try { s.acknowledgeNotification("use-stickers"); throw new AssertionError(); }
    catch (Exception expected) {}
    s.parent = true;
    db.failCommit = true;
    try { s.acknowledgeNotification("use-stickers"); throw new AssertionError(); }
    catch (java.io.IOException expected) {}
    check(db.docs.get("notifications/use-stickers").optString("status").equals("대기 중"), "failed approval stays pending");
    check(!db.docs.containsKey("logs/sticker-reward-stickers"), "failed approval grants nothing");
    db.failCommit = false; db.abortOnce = true;
    db.seed("logs/before", obj("round",25,"score",3,"executor","부모"));
    s.acknowledgeNotification("use-stickers");
    check(db.docs.get("logs/sticker-reward-stickers").optInt("score")==3, "approval grants exactly three");
    check(db.docs.get("logs/sticker-reward-stickers").optInt("round")==25, "approval uses active round");
    check(db.docs.containsKey("items/sticker-reward-stickers-lucky-5"), "reward crossing threshold creates ticket");
    check(db.docs.get("meta/state").optInt("lifetimeScore")==0, "system reward preserves lifetime rules");
    count=db.docs.size(); s.acknowledgeNotification("use-stickers");
    check(db.docs.size()==count, "repeat approval no-op");
    JSONObject duplicate=new JSONObject(db.docs.get("notifications/use-stickers").toString());
    put(duplicate,"status","대기 중"); db.seed("notifications/duplicate",duplicate);
    db.docs.remove("logs/sticker-reward-stickers");
    s.acknowledgeNotification("duplicate");
    check(!db.docs.containsKey("logs/sticker-reward-stickers"), "source marker prevents regrant after log deletion");
    db = new Fake(); s = fixture(db);
    db.seed("items/legacy",Store.item(24,"칭찬스티커 3장","랜덤박스"));
    s.use("legacy",0,0); s.parent=true;
    JSONObject legacy=db.docs.remove("notifications/use-legacy"); legacy.remove("itemId");
    db.seed("notifications/old-auto-id",legacy);
    put(db.docs.get("boards/25"),"targetScore",3);
    s.acknowledgeNotification("old-auto-id");
    check(db.docs.get("logs/sticker-reward-legacy").optInt("score")==3,"legacy pending use can be confirmed");
    check(db.docs.containsKey("items/board-completion-25"),"sticker reward completes board");
    db.seed("notifications/later",obj("status","대기 중","kind","roulette","text","칭찬스티커 3장"));
    s.dismissNotifications(Arrays.asList("old-auto-id"));
    check(db.docs.get("notifications/later").optString("status").equals("대기 중"),"bulk ignores unseen arrivals");
    db = new Fake(); s = fixture(db);
    db.seed("items/wait",Store.item(25,"스티커 3장","랜덤박스"));s.use("wait",0,0);s.parent=true;
    put(db.docs.get("boards/25"),"status","보상 수령 완료");
    try { s.acknowledgeNotification("use-wait"); throw new AssertionError(); } catch(Exception expected){}
    check(db.docs.get("notifications/use-wait").optString("status").equals("대기 중"),"no active board preserves pending reward");
    check(Store.stickerRewardCount(Store.item(25,"게임 3분","랜덤박스"))==0,"other numeric rewards excluded");

    db = new Fake(); s = fixture(db);
    JSONObject parentGame = Store.item(25, "게임 60분 (이월)", "보상");
    put(parentGame,"gameRollover",true);put(parentGame,"gameSettlementDate","2026-11-15");put(parentGame,"gameMinutes",60);
    db.seed("items/parent-game",parentGame);
    try { s.parentUseGame("parent-game",20); throw new AssertionError("child used parent action"); } catch(Exception expected){}
    s.parent=true;
    for(int amount:new int[]{0,-1,61}) {
      try { s.parentUseGame("parent-game",amount); throw new AssertionError("invalid amount accepted"); } catch(Exception expected){}
    }
    db.failCommit=true;
    try { s.parentUseGame("parent-game",20); throw new AssertionError(); } catch(java.io.IOException expected){}
    check(db.docs.get("items/parent-game").optString("status").equals("사용 전"),"failed parent redemption keeps balance");
    check(!db.docs.containsKey("items/parent-remainder-parent-game"),"failed parent redemption creates no remainder");
    db.failCommit=false;db.abortOnce=true;
    s.parentUseGame("parent-game",20);
    check(db.docs.get("items/parent-game").optString("name").equals("게임 20분 (이월)"),"parent records exact used minutes");
    check(db.docs.get("items/parent-game").optString("parentUseNoticeStatus").equals("대기 중"),"parent use creates child notice atomically");
    JSONObject parentRemaining=db.docs.get("items/parent-remainder-parent-game");
    check(parentRemaining.optInt("gameMinutes")==40,"parent split preserves forty minutes");
    check(parentRemaining.optString("gameSettlementDate").equals("2026-11-15"),"parent split preserves settlement date");
    check(!parentRemaining.has("parentUseNoticeStatus"),"remaining item does not duplicate notice");
    try { s.parentUseGame("parent-game",20); throw new AssertionError("double use accepted"); } catch(Exception expected){}
    check(db.docs.get("items/parent-remainder-parent-game").optInt("gameMinutes")==40,"duplicate parent use does not subtract again");
    try { s.dismissChildGameNotices(Arrays.asList("parent-game")); throw new AssertionError(); } catch(Exception expected){}
    s.parent=false;s.load();
    check(s.childGameNotices.size()==1,"child loads pending parent use");
    db.failCommit=true;
    try { s.dismissChildGameNotices(Arrays.asList("parent-game")); throw new AssertionError(); } catch(java.io.IOException expected){}
    db.failCommit=false;
    check(db.docs.get("items/parent-game").optString("parentUseNoticeStatus").equals("대기 중"),"failed notice acknowledgement remains pending");
    JSONObject later=new JSONObject(db.docs.get("items/parent-game").toString());db.seed("items/later-parent-use",later);
    s.dismissChildGameNotices(Arrays.asList("parent-game","parent-game"));s.load();
    check(s.childGameNotices.size()==1,"child acknowledgement only dismisses visible IDs");
    s.parent=true;s.parentUseGame("parent-remainder-parent-game",40);
    check(!db.docs.containsKey("items/parent-remainder-parent-remainder-parent-game"),"full use makes no empty remainder");
    db.seed("items/not-game",Store.item(25,"칭찬스티커 3장","랜덤박스"));
    try { s.parentUseGame("not-game",1); throw new AssertionError(); } catch(Exception expected){}
    check(db.docs.get("items/not-game").optString("status").equals("사용 전"),"parent action excludes non-game reward");
    db.seed("items/child-used",obj("name","게임 30분","status","사용 후"));
    try { s.parentUseGame("child-used",10); throw new AssertionError(); } catch(Exception expected){}
    check(!db.docs.get("items/child-used").has("parentUseNoticeStatus"),"child-first race cannot charge twice");
    db=new Fake();s=fixture(db);s.parent=true;
    db.seed("items/gift",Store.item(25,"아이스크림","랜덤박스"));
    s.parentUseReward("gift","주말에 먹었어요");
    check(db.docs.get("items/gift").optString("useReason").equals("주말에 먹었어요"),"reason retained");
    check(db.docs.get("items/gift").optString("parentUseNoticeText").contains("주말에 먹었어요"),"reason in child notice");
    try{s.parentUseReward("gift","again");throw new AssertionError();}catch(Exception expected){}
    db.seed("items/retry-parent",Store.item(25,"룰렛 다시돌리기","랜덤박스"));
    s.parentUseReward("retry-parent","");
    check(db.docs.containsKey("items/retry_retry-parent"),"parent retry creates ticket");
    db=new Fake();s=fixture(db);s.parent=true;
    s.stamp("숙제","어제 숙제",5,"dated","2026-10-01");
    check(db.docs.get("logs/dated").optString("effectiveDate").equals("2026-10-01"),"selected effective day stored");
    check(db.docs.get("logs/dated").optInt("round")==25,"dated stamp stays on active board");
    check(db.docs.get("logs/dated-bonus-0").optString("effectiveDate").equals("2026-10-01"),"bonus shares effective day");
    check(!db.docs.get("logs/dated").optString("date").startsWith("2026-10-01"),"actual creation date preserved");
    db=new Fake();s=fixture(db);s.parent=true;
    s.addReason(false,"새 칭찬",3);
    JSONArray rs=Store.array(db.docs.get("meta/state"),"praiseReasons");
    check(rs.optJSONObject(rs.length()-1).optInt("count")==3,"new reason retains default count");
    int prior=rs.length();
    try{s.addReason(false,"새 칭찬",3);throw new AssertionError();}catch(Exception expected){}
    check(Store.array(db.docs.get("meta/state"),"praiseReasons").length()==prior,"duplicate does not overwrite list");
    s.addReason(true,"새 차감",1);
    check(Store.array(db.docs.get("meta/state"),"penaltyReasons").toString().contains("새 차감"),"penalty reason registration");
    s.parent=false;
    try{s.addReason(false,"child",1);throw new AssertionError();}catch(Exception expected){}
    check(Store.array(db.docs.get("meta/state"),"praiseReasons").length()==prior,"child cannot register reasons");
    check(Store.dueRoutines("2026-11-23",java.time.ZonedDateTime.parse("2026-11-23T06:59:00+09:00"),new HashSet<>()).size()==0,"no prompt before due hour");
    check(Store.dueRoutines("2026-11-23",java.time.ZonedDateTime.parse("2026-11-23T23:00:00+09:00"),new HashSet<>()).size()==6,"six distinct slots at night");
    Set<String> done=new HashSet<>();done.add("routine-2026-11-23-2");
    check(Store.dueRoutines("2026-11-23",java.time.ZonedDateTime.parse("2026-11-24T07:00:00+09:00"),done).size()==6,"carry previous day and keep evening meal separate");
    db=new Fake();s=fixture(db);s.parent=true;
    String yesterday=java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul")).minusDays(1).toString();
    db.docs.get("meta/state").put("routineStartDate",yesterday);
    s.addReason(false,"기상시간 준수",3);
    db.failCommit=true;
    try{s.decideRoutine(yesterday,0,true);throw new AssertionError();}catch(Exception expected){}
    db.failCommit=false;
    check(!db.docs.containsKey("meta/routine-"+yesterday+"-0"),"failed approval remains pending");
    s.decideRoutine(yesterday,0,true);
    JSONObject routineLog=db.docs.get("logs/routine-"+yesterday+"-0");
    check(routineLog.optInt("score")==3 && routineLog.optString("effectiveDate").equals(yesterday),"configured count and effective day");
    int lifetime=db.docs.get("meta/state").optInt("lifetimeScore");
    s.decideRoutine(yesterday,0,true);s.decideRoutine(yesterday,0,false);
    check(db.docs.get("meta/state").optInt("lifetimeScore")==lifetime,"repeated approval cannot award twice");
    check(db.docs.get("meta/routine-"+yesterday+"-0").optString("routineStatus").equals("approved"),"skip cannot overwrite approval");
    s.decideRoutine(yesterday,1,false);s.decideRoutine(yesterday,1,true);
    check(!db.docs.containsKey("logs/routine-"+yesterday+"-1"),"skipped slot cannot be awarded");
    s.loadRoutines();
    check(s.routinePending.stream().noneMatch(x->x.optString("day").equals(yesterday)&&x.optInt("slot")<2),"processed slots excluded from pending");
    s.parent=false;
    try{s.decideRoutine(yesterday,2,true);throw new AssertionError();}catch(Exception expected){}
    check(!db.docs.containsKey("meta/routine-"+yesterday+"-2"),"child cannot approve routine");
    check(Store.dueRoutines("2026-11-24",java.time.ZonedDateTime.parse("2026-11-24T21:59:00+09:00"),new HashSet<>()).size()==5,"math not due before 22");
    check(Store.dueRoutines("2026-11-24",java.time.ZonedDateTime.parse("2026-11-24T22:00:00+09:00"),new HashSet<>()).size()==7,"math and bedtime separately due at 22");
    check(Store.ROUTINE_NAMES[6].equals("수학연산 10문제 맞춤"),"math slot appended without changing existing IDs");
    db=new Fake();s=fixture(db);s.parent=true;
    db.docs.get("meta/state").put("routineStartDate",yesterday);db.docs.get("meta/state").put("lifetimeScore",28);
    db.seed("logs/base",obj("round",25,"score",24,"executor","시스템","date","2026-11-01T00:00:00Z","effectiveDate",yesterday));
    db.seed("logs/streak",obj("round",25,"score",4,"executor","엄빠","date","2026-11-01T01:00:00Z","effectiveDate",yesterday));
    s.load();s.decideRoutine(yesterday,0,true);
    check(Store.sum(db.query("logs","round",25,null))==30,"28 plus stamp and combo fills board");
    s.decideRoutine(yesterday,1,true);s.decideRoutine(yesterday,2,true);
    check(Store.sum(db.query("logs","round",25,null))==30 && Store.sum(db.query("logs","round",26,null))==2,"three approvals carry two points to next board");
    check(db.docs.get("boards/26").optInt("targetScore")==30 && db.docs.get("boards/26").optString("reward").equals(db.docs.get("boards/25").optString("reward")),"same target and reward");
    check(db.docs.get("meta/state").optInt("lifetimeScore")==31,"carry does not increase lifetime score");
    s.decideRoutine(yesterday,2,true);check(Store.sum(db.query("logs","round",26,null))==2,"retry after rollover does not duplicate");
    db=new Fake();s=fixture(db);s.parent=true;
    db.seed("logs/large",obj("round",25,"score",95,"executor","엄빠","date","2026-11-01T00:00:00Z","effectiveDate",yesterday));
    db.failCommit=true;try{s.splitOverflow(25);throw new AssertionError();}catch(Exception expected){}db.failCommit=false;
    check(Store.sum(db.query("logs","round",25,null))==95,"failed carry retains all points");
    s.splitOverflow(25);
    check(Store.sum(db.query("logs","round",25,null))==30 && Store.sum(db.query("logs","round",26,null))==30 && Store.sum(db.query("logs","round",27,null))==30 && Store.sum(db.query("logs","round",28,null))==5,"large overflow spans multiple boards");
    check(db.docs.get("logs/large-carry-28-2").optString("effectiveDate").equals(yesterday),"carry preserves effective date");
    JSONObject configured=obj("praiseReasons",arr(obj("name","기상 시간 준수","count",2),obj("name","등교준비시간 준수","count",3),obj("name","상차리기 및 치우기","count",4),obj("name","약속시간 준수 숙제","count",5),obj("name","취침시간 준수","count",6),obj("name","수학10문제 맞춤","count",3)));
    int[] expectedCounts={2,3,4,4,5,6,3};
    for(int i=0;i<7;i++)check(Store.routineCount(configured,i)==expectedCounts[i],"configured count slot "+i);
    check(Store.routineCount(obj(),6)==3,"math defaults to three");
    try{Store.routineCount(obj("praiseReasons",arr(obj("name","수학10문제 맞춤","count",0))),6);throw new AssertionError();}catch(IllegalArgumentException expected){}
    db=new Fake();s=fixture(db);s.parent=true;db.docs.get("meta/state").put("routineStartDate","2026-11-24");
    s.addReason(false,"수학10문제 맞춤",3);s.decideRoutine("2026-11-24",6,true);
    check(db.docs.get("logs/routine-2026-11-24-6").optInt("score")==3,"math approval actually grants three");
    check(db.docs.get("logs/routine-2026-11-24-6").optString("reason").equals("수학10문제 맞춤"),"matched reason name retained");
    db=new Fake();s=fixture(db);s.parent=false;
    db.seed("items/coupon",Store.item(25,"게임시간 10분 추가","랜덤박스"));s.use("coupon",0,0);
    check(db.docs.get("items/game-coupon-coupon").optString("type").equals("보상"),"coupon creates real reward");
    check(Store.parentGameMinutes(db.docs.get("items/game-coupon-coupon"))==10,"coupon credits ten minutes");
    s.use("coupon",0,0);check(db.docs.get("items/coupon").optString("status").equals("사용 후"),"coupon consumed once");
    s.parent=true;db.seed("items/coupon2",Store.item(25,"게임 30분 추가","랜덤박스"));s.parentUseGame("coupon2",30,"교환");
    check(Store.parentGameMinutes(db.docs.get("items/game-coupon-coupon2"))==30,"parent converts coupon");
    s.parentUseGame("game-coupon-coupon2",10,"게임");check(Store.parentGameMinutes(db.docs.get("items/parent-remainder-game-coupon-coupon2"))==20,"actual game use reduces balance");
    for(String date:new String[]{"2026-11-28","2026-11-29"}) {
      List<JSONObject> due=Store.dueRoutines(date,java.time.ZonedDateTime.parse(date+"T23:00:00+09:00"),new HashSet<>());
      check(due.size()==4 && due.stream().noneMatch(x->x.optInt("slot")==1||x.optInt("slot")==4||x.optInt("slot")==6),"weekend excludes school homework math");
    }
    check(Store.dueRoutines("2026-11-30",java.time.ZonedDateTime.parse("2026-11-30T23:00:00+09:00"),new HashSet<>()).size()==7,"weekday retains all routines");
    check(Store.dueRoutines("2026-11-28",java.time.ZonedDateTime.parse("2026-11-30T23:00:00+09:00"),new HashSet<>()).size()==15,"weekend backlog excludes weekday-only routines");
    for(String date:new String[]{"2026-12-12","2026-12-13"}) {
      List<JSONObject> due=Store.dueRoutines(date,java.time.ZonedDateTime.parse(date+"T23:00:00+09:00"),new HashSet<>());
      check(due.size()==6 && due.stream().anyMatch(x->x.optInt("slot")==4) && due.stream().anyMatch(x->x.optInt("slot")==7) && due.stream().noneMatch(x->x.optInt("slot")==1||x.optInt("slot")==6),"weekend homework and scheduler only");
    }
    check(Store.dueRoutines("2026-12-09",java.time.ZonedDateTime.parse("2026-12-09T17:59:00+09:00"),new HashSet<>()).stream().noneMatch(x->x.optInt("slot")==7),"scheduler not before 18");
    check(Store.dueRoutines("2026-12-09",java.time.ZonedDateTime.parse("2026-12-09T18:00:00+09:00"),new HashSet<>()).stream().anyMatch(x->x.optInt("slot")==7),"scheduler due at 18");
    check(Store.routineCount(obj("praiseReasons",arr(obj("name","가족스케줄러 문제 풀기","count",2))),7)==2,"scheduler configured count");
    System.out.println("PASS: " + checks + " checks; no production writes");
  }
}
