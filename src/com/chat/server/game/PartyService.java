package com.chat.server.game;

import com.chat.common.protocol.*;
import com.chat.common.util.Json;
import com.chat.server.dao.*;
import com.chat.server.net.ChannelRegistry;
import com.chat.server.service.MessageService;
import com.google.gson.*;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.*;

/** 一个会话一桌。事件只通知有更新，手牌和题目由玩家单独获取。 */
public final class PartyService {
    private final ChannelRegistry registry;
    private final GroupDao groups = new GroupDao();
    private final FriendDao friends = new FriendDao();
    private final UserDao users = new UserDao();
    private final Map<String, Room> rooms = new ConcurrentHashMap<>();
    private static final List<String> WORDS = List.of(
            "热气球", "熊猫", "长颈鹿", "自行车", "西瓜", "冰淇淋", "向日葵", "章鱼", "雪人", "火车",
            "仙人掌", "小提琴", "月亮", "雨伞", "大象", "胡萝卜", "风筝", "灯塔", "洗衣机", "汉堡包",
            "斑马", "飞机", "蝴蝶", "太阳镜", "书包", "草莓", "潜水艇", "蛋糕", "蜗牛", "海豚",
            "企鹅", "恐龙", "吉他", "摩天轮", "火山", "猫头鹰", "螃蟹", "彩虹", "骆驼", "足球");

    public PartyService(ChannelRegistry registry) {
        this.registry = registry;
        var timer = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("party-sweep").factory());
        timer.scheduleAtFixedRate(() -> {
            long now = System.currentTimeMillis();
            rooms.forEach((key, room) -> {
                synchronized (room) {
                    room.tick(now);
                    if (room.phase.equals("end") && now >= room.deadline) rooms.remove(key, room);
                }
            });
        }, 1, 1, TimeUnit.SECONDS);
    }

    public Envelope handle(long uid, JsonObject args) {
        Envelope response = new Envelope();
        response.type = MsgType.ACK;
        response.ts = System.currentTimeMillis();
        try {
            response.data = dispatch(uid, args);
        } catch (IllegalArgumentException e) {
            response.code = ErrorCode.INVALID_INPUT;
            response.msg = e instanceof NumberFormatException ? "参数格式有误" : e.getMessage();
        } catch (SQLException e) {
            response.code = ErrorCode.INTERNAL;
            response.msg = "游戏服务暂时不可用";
        } catch (RuntimeException e) {
            response.code = ErrorCode.INVALID_INPUT;
            response.msg = "游戏参数有误";
        }
        return response;
    }

    private JsonObject dispatch(long uid, JsonObject args) throws SQLException {
        boolean group = args.has("groupId");
        long target = args.get(group ? "groupId" : "peerId").getAsLong();
        String key = group ? "g:" + target : MessageService.convKey(uid, target);
        String action = args.get("action").getAsString();
        Room room = rooms.get(key);
        if (room == null && action.equals("state")) return new JsonObject();
        if (group) {
            var info = groups.findById(target);
            require(info != null && groups.isMember(target, uid), "请先加入群聊");
            require(!info.anonymousEnabled, "匿名群暂停游戏，关闭匿名后可继续");
        } else {
            require(friends.status(uid, target) == 1, "请先添加好友");
        }
        boolean create = action.equals("create");
        if (create) {
            String kind = args.get("kind").getAsString();
            require(kind.equals("draw") || group && kind.equals("cards"), "斗地主需要三人群聊");
            Room fresh = new Room(kind, uid, users.findById(uid).nickname);
            if (room == null) {
                require(rooms.putIfAbsent(key, fresh) == null, "已有游戏，请刷新");
            } else synchronized (room) {
                require(room.phase.equals("end") && rooms.replace(key, room, fresh), "本会话已有游戏");
            }
            room = fresh;
        }
        require(room != null, "游戏已结束");
        JsonObject result;
        List<Long> audience;
        synchronized (room) {
            require(rooms.get(key) == room, "房间已更新");
            room.tick(System.currentTimeMillis());
            if (!create && !action.equals("state")) {
                require(room.id.equals(args.get("room").getAsString()), "房间已更新");
                if (action.equals("join")) {
                    require(room.phase.equals("wait") && !room.ids.contains(uid), "无法重复加入");
                    require(room.ids.size() < room.max(), "人数已满");
                    room.add(uid, users.findById(uid).nickname);
                } else {
                    room.act(room.ids.indexOf(uid), action, args);
                }
                room.version++;
            }
            if (action.equals("state") && room.id.equals(text(args,"room"))
                    && args.has("version") && args.get("version").getAsInt() == room.version) {
                JsonObject same = new JsonObject();
                same.addProperty("unchanged", true);
                return same;
            }
            result = room.view(uid);
            audience = List.copyOf(room.ids);
        }
        if (!action.equals("state")) {
            if (create) audience = group ? groups.memberIds(target) : List.of(target);
            Envelope event = new Envelope();
            event.type = MsgType.EVENT;
            event.ts = System.currentTimeMillis();
            event.data = new JsonObject();
            event.data.addProperty("event", "PARTY_UPDATE");
            event.data.addProperty(group ? "groupId" : "peerId", group ? target : uid);
            event.data.addProperty("created", create);
            event.data.addProperty("kind", room.kind);
            for (long member : audience) if (member != uid) registry.push(member, event);
        }
        return result;
    }

    private static String text(JsonObject o, String key) { return o.has(key) ? o.get(key).getAsString() : ""; }
    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalArgumentException(reason);
    }

    private static final class Room {
        final String id = UUID.randomUUID().toString();
        final String kind;
        String phase = "wait", notice = "";
        long deadline = System.currentTimeMillis() + 300_000;
        int version = 1, round = -1, points;
        final List<Long> ids = new ArrayList<>();
        final List<String> names = new ArrayList<>();
        final List<String> words = new ArrayList<>(WORDS);
        final List<int[]> strokes = new ArrayList<>();
        final int[] scores = new int[6];
        Landlord cards;

        Room(String kind, long host, String nickname) {
            this.kind = kind;
            add(host, nickname);
            Collections.shuffle(words);
        }
        void add(long uid, String name) { ids.add(uid); names.add(name); }
        int max() { return kind.equals("cards") ? 3 : 6; }
        void end(String reason) {
            phase = "end";
            notice = reason;
            deadline = System.currentTimeMillis() + 120_000;
        }
        void tick(long now) {
            if (now < deadline || phase.equals("end")) return;
            if (phase.equals("draw")) reveal("时间到");
            else if (phase.equals("reveal")) nextRound();
            else end("等待超时，本局结束");
            version++;
        }
        void nextRound() {
            if (round + 1 >= ids.size()) {
                int best = Arrays.stream(scores).max().orElse(0);
                end(best == 0 ? "本局无人猜中" : "本局最高分 · " + best + " 分");
                return;
            }
            round++;
            notice = "";
            phase = "draw";
            strokes.clear();
            points = 0;
            deadline = System.currentTimeMillis() + 90_000;
        }
        void reveal(String reason) {
            phase = "reveal";
            notice = reason + " · 答案是「" + words.get(round) + "」";
            deadline = System.currentTimeMillis() + 4_000;
        }
        void act(int seat, String action, JsonObject args) {
            require(seat >= 0 && !phase.equals("end"), "你不在进行中的游戏里");
            if (action.equals("leave")) {
                if (phase.equals("wait") && seat > 0) {
                    ids.remove(seat);
                    names.remove(seat);
                } else end(names.get(seat) + " 已退出，本局结束");
                return;
            }
            if (phase.equals("wait")) {
                require(action.equals("start") && seat == 0, "等待房主开始");
                if (kind.equals("draw")) {
                    require(ids.size() >= 2, "至少需要两人");
                    nextRound();
                } else {
                    require(ids.size() == 3, "需要三人入座");
                    cards = new Landlord();
                    phase = "cards";
                    deadline = System.currentTimeMillis() + 120_000;
                }
                return;
            }
            if (phase.equals("cards")) {
                require(args.get("version").getAsInt() == version, "牌局已更新");
                switch (action) {
                    case "bid" -> cards.bid(seat, args.get("score").getAsInt());
                    case "pass" -> cards.play(seat, List.of());
                    case "play" -> {
                        List<Integer> chosen = new ArrayList<>();
                        for (var c : args.getAsJsonArray("cards")) chosen.add(c.getAsInt());
                        require(!chosen.isEmpty(), "请选择要出的牌");
                        cards.play(seat, chosen);
                    }
                    default -> throw new IllegalArgumentException("无效操作");
                }
                deadline = System.currentTimeMillis() + 120_000;
                if (cards.winner >= 0) end((cards.winner == cards.landlord ? "地主" : "农民") + "获胜 · " + names.get(seat) + " 出完了手牌");
                return;
            }
            require(phase.equals("draw") && args.get("round").getAsInt() == round, "本轮已结束");
            if (action.equals("guess")) {
                require(seat != round, "画手不能猜词");
                String guess = text(args,"guess").strip();
                require(!guess.isEmpty() && guess.length() <= 24, "请输入猜测的词语");
                if (guess.equals(words.get(round))) {
                    scores[seat] += 2;
                    scores[round]++;
                    reveal(names.get(seat) + " 猜对了");
                } else notice = names.get(seat) + " 猜了「" + guess + "」";
                return;
            }
            require(seat == round, "本轮请猜词");
            switch (action) {
                case "clear" -> { strokes.clear(); points = 0; }
                case "skip" -> reveal("画手跳过了本题");
                case "stroke" -> {
                    var line = args.getAsJsonArray("line");
                    int n = line.size();
                    require(n >= 4 && n <= 514 && n % 2 == 0 && points + n <= 24000, "画布已满，请清空重画");
                    int[] values = new int[n];
                    for (int i = 0; i < n; i++) {
                        int value = line.get(i).getAsInt();
                        require(value >= 0 && value <= (i == 0 ? 6 : i == 1 ? 30 : i % 2 == 0 ? 720 : 480), "无效笔画");
                        values[i] = value;
                    }
                    strokes.add(values);
                    points += n;
                }
                default -> throw new IllegalArgumentException("无效操作");
            }
        }

        JsonObject view(long uid) {
            int me = ids.indexOf(uid);
            JsonObject v = new JsonObject();
            v.addProperty("room", id);
            v.addProperty("version", version);
            v.addProperty("kind", kind);
            v.addProperty("phase", phase);
            v.addProperty("seat", me);
            v.addProperty("remaining", Math.max(0, deadline - System.currentTimeMillis()));
            v.addProperty("notice", notice);
            v.add("names", Json.toTree(names));
            if (me < 0) return v;
            if (round >= 0) {
                v.addProperty("round", round);
                v.addProperty("length", words.get(round).length());
                if (round == me && phase.equals("draw")) v.addProperty("word", words.get(round));
                v.add("scores", Json.toTree(Arrays.copyOf(scores, ids.size())));
                v.add("strokes", Json.toTree(strokes));
            }
            if (cards != null) {
                v.addProperty("turn", cards.turn);
                v.addProperty("landlord", cards.landlord);
                v.addProperty("score", cards.score);
                v.addProperty("log", cards.log);
                v.addProperty("leader", cards.leader);
                v.add("hand", Json.toTree(cards.hands.get(me)));
                v.add("counts", Json.toTree(cards.hands.stream().map(List::size).toList()));
                v.add("table", Json.toTree(cards.table));
                if (cards.landlord >= 0) v.add("kitty", Json.toTree(cards.kitty));
            }
            return v;
        }
    }
}
