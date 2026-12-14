package com.chat.server.game;

import com.chat.common.model.User;
import com.chat.common.protocol.Envelope;
import com.chat.common.protocol.ErrorCode;
import com.chat.common.protocol.MsgType;
import com.chat.common.util.Json;
import com.chat.server.dao.FriendDao;
import com.chat.server.dao.GameDao;
import com.chat.server.dao.UserDao;
import com.chat.server.net.ChannelRegistry;
import com.chat.server.service.MessageService;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 五子棋对局：15×15，发起人执黑先行。
 * 对局进行中以内存为准，每步写穿 t_game；落子超时 60 秒判流局，邀请 60 秒未接受自动失效。
 */
public final class GameService {

    public static final int SIZE = 15;
    private static final long INVITE_TTL_MS = 60_000;
    private static final long MOVE_TIMEOUT_MS = 60_000;
    private static final long FINISH_TTL_MS = 120_000;

    private final FriendDao friendDao = new FriendDao();
    private final UserDao userDao = new UserDao();
    private final GameDao gameDao = new GameDao();
    private final ChannelRegistry registry;
    private final Map<Long, Game> games = new ConcurrentHashMap<>();
    private final Map<Long, Game> finishedGames = new ConcurrentHashMap<>();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "game-timer");
        thread.setDaemon(true);
        return thread;
    });

    public GameService(ChannelRegistry registry) {
        this.registry = registry;
        timer.scheduleAtFixedRate(this::sweep, 5, 5, TimeUnit.SECONDS);
    }

    public Envelope invite(long userId, JsonObject data) {
        Long toId = longValue(data, "toUserId");
        if (toId == null || toId == userId) {
            return fail(ErrorCode.ILLEGAL_TARGET, "非法邀请对象");
        }
        try {
            if (friendDao.status(userId, toId) != 1) {
                return fail(ErrorCode.NO_PERMISSION, "只能邀请好友");
            }
            // 两端都只有一个棋盘，交叉邀请时也只能生成一局。
            long gameId;
            synchronized (games) {
                for (Game existing : games.values()) {
                    if (existing.blackId == userId || existing.whiteId == userId
                            || existing.blackId == toId || existing.whiteId == toId) {
                        return fail(ErrorCode.ILLEGAL_TARGET, "已有邀请或对局进行中");
                    }
                }
                gameId = gameDao.insert(MessageService.convKey(userId, toId), userId, toId, userId);
                games.put(gameId, new Game(gameId, userId, toId));
            }

            JsonObject payload = new JsonObject();
            payload.addProperty("gameId", gameId);
            payload.addProperty("fromUserId", userId);
            payload.addProperty("fromName", name(userId));
            payload.addProperty("size", SIZE);
            registry.push(toId, event("GAME_INVITE", payload));

            JsonObject ack = new JsonObject();
            ack.addProperty("gameId", gameId);
            return ok("邀请已发出", ack);
        } catch (SQLException e) {
            return dbError("发起对局", e);
        }
    }

    public Envelope accept(long userId, JsonObject data) {
        Long gameId = longValue(data, "gameId");
        Game game = gameId == null ? null : games.get(gameId);
        if (game == null) {
            return fail(ErrorCode.NOT_FOUND, "对局不存在或已结束");
        }
        synchronized (game) {
            if (games.get(game.id) != game || game.finished) {
                return fail(ErrorCode.NOT_FOUND, "对局不存在或已结束");
            }
            if (game.started) {
                return fail(ErrorCode.INVALID_INPUT, "对局已经开始");
            }
            if (userId != game.whiteId) {
                return fail(ErrorCode.NO_PERMISSION, "只有被邀请方能接受");
            }
            game.started = true;
            game.lastActionAt = System.currentTimeMillis();
            try {
                gameDao.update(game.id, movesJson(game), 1, game.turnUserId, false);
            } catch (SQLException e) {
                game.started = false;
                return dbError("开始对局", e);
            }
            JsonObject payload = statePayload(game);
            broadcast(game, event("GAME_START", payload));
            return ok("对局开始", payload);
        }
    }

    public Envelope decline(long userId, JsonObject data) {
        Long gameId = longValue(data, "gameId");
        Game game = gameId == null ? null : games.get(gameId);
        if (game == null) {
            return fail(ErrorCode.NOT_FOUND, "对局不存在或已结束");
        }
        synchronized (game) {
            if (games.get(game.id) != game || game.finished) {
                return fail(ErrorCode.NOT_FOUND, "对局不存在或已结束");
            }
            if (userId != game.whiteId || game.started) {
                return fail(ErrorCode.NO_PERMISSION, "无法拒绝该邀请");
            }
            games.remove(gameId);
            deleteRow(gameId);
            JsonObject payload = new JsonObject();
            payload.addProperty("gameId", gameId);
            registry.push(game.blackId, event("GAME_DECLINE", payload));
            return ok("已拒绝", null);
        }
    }

    public Envelope move(long userId, JsonObject data) {
        Long gameId = longValue(data, "gameId");
        Integer x = intValue(data, "x");
        Integer y = intValue(data, "y");
        Game game = gameId == null ? null : games.get(gameId);
        if (game == null) {
            return fail(ErrorCode.NOT_FOUND, "对局不存在或已结束");
        }
        if (x == null || y == null || x < 0 || x >= SIZE || y < 0 || y >= SIZE) {
            return fail(ErrorCode.INVALID_INPUT, "落子坐标不合法");
        }
        synchronized (game) {
            if (game.finished) {
                return fail(ErrorCode.NOT_FOUND, "对局已结束");
            }
            if (!game.started) {
                return fail(ErrorCode.INVALID_INPUT, "对局还没开始");
            }
            if (userId != game.blackId && userId != game.whiteId) {
                return fail(ErrorCode.NO_PERMISSION, "你不在该对局中");
            }
            if (game.turnUserId != userId) {
                return fail(ErrorCode.INVALID_INPUT, "还没轮到你");
            }
            if (game.board[y][x] != 0) {
                return fail(ErrorCode.INVALID_INPUT, "该位置已经有棋子");
            }
            int color = userId == game.blackId ? 1 : 2;
            long previousTurn = game.turnUserId;
            long previousAction = game.lastActionAt;
            game.board[y][x] = color;
            game.moves.add(new int[]{x, y, color});
            boolean win = wins(game.board, x, y, color);
            boolean full = game.moves.size() == SIZE * SIZE;
            game.turnUserId = userId == game.blackId ? game.whiteId : game.blackId;
            game.lastActionAt = System.currentTimeMillis();

            JsonObject payload = new JsonObject();
            payload.addProperty("gameId", gameId);
            payload.addProperty("x", x);
            payload.addProperty("y", y);
            payload.addProperty("userId", userId);
            payload.addProperty("nextUserId", game.turnUserId);
            payload.addProperty("size", SIZE);

            if (win || full) {
                int state = win ? (color == 1 ? 2 : 3) : 4;
                try {
                    gameDao.update(game.id, movesJson(game), state, game.turnUserId, true);
                } catch (SQLException e) {
                    rollbackMove(game, x, y, previousTurn, previousAction);
                    return dbError("保存对局", e);
                }
                game.winnerId = win ? userId : 0;
                game.draw = !win;
                game.reason = win ? "win" : "full";
                finishGame(game);
                payload.addProperty("winnerId", game.winnerId);
                payload.addProperty("draw", game.draw);
                payload.addProperty("reason", game.reason);
                broadcast(game, event("GAME_END", payload));
            } else {
                try {
                    gameDao.update(game.id, movesJson(game), 1, game.turnUserId, false);
                } catch (SQLException e) {
                    rollbackMove(game, x, y, previousTurn, previousAction);
                    return dbError("保存对局", e);
                }
                payload.addProperty("winnerId", 0);
                broadcast(game, event("GAME_MOVE", payload));
            }
            return ok("ok", payload);
        }
    }

    /** 网页端轮询对局：返回当前棋盘与轮次，供 SSE 被隧道缓冲时补齐。 */
    public Envelope state(long userId, JsonObject data) {
        Long gameId = longValue(data, "gameId");
        Game game = gameId == null ? null : games.get(gameId);
        if (game == null && gameId != null) {
            game = finishedGames.get(gameId);
        }
        if (game == null) {
            return fail(ErrorCode.NOT_FOUND, "对局不存在或已结束");
        }
        synchronized (game) {
            if (userId != game.blackId && userId != game.whiteId) {
                return fail(ErrorCode.NO_PERMISSION, "你不在该对局中");
            }
            JsonObject payload = statePayload(game);
            payload.addProperty("started", game.started);
            payload.addProperty("finished", game.finished);
            if (game.finished) {
                payload.addProperty("winnerId", game.winnerId);
                payload.addProperty("draw", game.draw);
                if (game.reason != null) {
                    payload.addProperty("reason", game.reason);
                }
            }
            JsonArray moves = new JsonArray();
            for (int[] move : game.moves) {
                JsonObject item = new JsonObject();
                item.addProperty("x", move[0]);
                item.addProperty("y", move[1]);
                item.addProperty("u", move[2]);
                moves.add(item);
            }
            payload.add("moves", moves);
            return ok("ok", payload);
        }
    }

    /** 轮询模式下的待接受邀请，避免网页关闭 SSE 后收不到 GAME_INVITE。 */
    public Envelope pending(long userId, JsonObject data) {
        JsonArray invites = new JsonArray();
        JsonObject payload = new JsonObject();
        for (Game game : games.values()) {
            synchronized (game) {
                if (games.get(game.id) != game || game.finished) continue;
                if (game.started && (game.blackId == userId || game.whiteId == userId)) {
                    payload.addProperty("activeId", game.id);
                    continue;
                }
                if (game.blackId == userId) payload.addProperty("outgoingId", game.id);
                if (game.whiteId != userId) {
                    continue;
                }
                JsonObject item = new JsonObject();
                item.addProperty("gameId", game.id);
                item.addProperty("fromUserId", game.blackId);
                item.addProperty("fromName", name(game.blackId));
                item.addProperty("size", SIZE);
                invites.add(item);
            }
        }
        payload.add("invites", invites);
        return ok("ok", payload);
    }

    public Envelope resign(long userId, JsonObject data) {
        Long gameId = longValue(data, "gameId");
        Game game = gameId == null ? null : games.get(gameId);
        if (game == null) {
            return fail(ErrorCode.NOT_FOUND, "对局不存在或已结束");
        }
        synchronized (game) {
            if (game.finished) {
                return fail(ErrorCode.NOT_FOUND, "对局已结束");
            }
            if (userId != game.blackId && userId != game.whiteId) {
                return fail(ErrorCode.NO_PERMISSION, "你不在该对局中");
            }
            if (!game.started || games.get(game.id) != game) {
                return fail(ErrorCode.INVALID_INPUT, "对局还没开始");
            }
            game.winnerId = userId == game.blackId ? game.whiteId : game.blackId;
            game.draw = false;
            game.reason = "resign";
            try {
                gameDao.update(game.id, movesJson(game), 6, game.turnUserId, true);
            } catch (SQLException e) {
                game.finished = false;
                return dbError("认输", e);
            }
            finishGame(game);
            JsonObject payload = new JsonObject();
            payload.addProperty("gameId", gameId);
            payload.addProperty("winnerId", game.winnerId);
            payload.addProperty("draw", false);
            payload.addProperty("reason", "resign");
            broadcast(game, event("GAME_END", payload));
            return ok("已认输", payload);
        }
    }

    private JsonObject statePayload(Game game) {
        JsonObject payload = new JsonObject();
        payload.addProperty("gameId", game.id);
        payload.addProperty("blackUserId", game.blackId);
        payload.addProperty("whiteUserId", game.whiteId);
        payload.addProperty("blackName", name(game.blackId));
        payload.addProperty("whiteName", name(game.whiteId));
        payload.addProperty("nextUserId", game.turnUserId);
        payload.addProperty("size", SIZE);
        return payload;
    }

    private String name(long userId) {
        try {
            User user = userDao.findById(userId);
            return user == null ? "对手" : user.nickname;
        } catch (SQLException e) {
            return "对手";
        }
    }

    /** 四方向扫描连续五子。 */
    private static boolean wins(int[][] board, int x, int y, int color) {
        int[][] directions = {{1, 0}, {0, 1}, {1, 1}, {1, -1}};
        for (int[] direction : directions) {
            int count = 1;
            for (int sign = -1; sign <= 1; sign += 2) {
                int nx = x + direction[0] * sign;
                int ny = y + direction[1] * sign;
                while (nx >= 0 && nx < SIZE && ny >= 0 && ny < SIZE
                        && board[ny][nx] == color) {
                    count++;
                    nx += direction[0] * sign;
                    ny += direction[1] * sign;
                }
            }
            if (count >= 5) {
                return true;
            }
        }
        return false;
    }

    private void sweep() {
        long now = System.currentTimeMillis();
        for (Game game : new ArrayList<>(finishedGames.values())) {
            if (now - game.endedAt > FINISH_TTL_MS) {
                finishedGames.remove(game.id, game);
            }
        }
        for (Game game : new ArrayList<>(games.values())) {
            synchronized (game) {
                if (games.get(game.id) != game) {
                    continue;
                }
                if (!game.started) {
                    if (now - game.lastActionAt > INVITE_TTL_MS) {
                        games.remove(game.id);
                        deleteRow(game.id);
                        JsonObject payload = new JsonObject();
                        payload.addProperty("gameId", game.id);
                        payload.addProperty("reason", "timeout");
                        registry.push(game.blackId, event("GAME_DECLINE", payload));
                    }
                    continue;
                }
                if (now - game.lastActionAt <= MOVE_TIMEOUT_MS) {
                    continue;
                }
                game.winnerId = 0;
                game.draw = true;
                game.reason = "timeout";
                try {
                    gameDao.update(game.id, movesJson(game), 5, game.turnUserId, true);
                } catch (SQLException e) {
                    System.err.println("[GAME] 保存超时流局失败: " + e.getMessage());
                }
                finishGame(game);
                JsonObject payload = new JsonObject();
                payload.addProperty("gameId", game.id);
                payload.addProperty("winnerId", 0);
                payload.addProperty("draw", true);
                payload.addProperty("reason", "timeout");
                payload.addProperty("turnUserId", game.turnUserId);
                broadcast(game, event("GAME_END", payload));
            }
        }
    }

    /** 结束的对局保留两分钟，供漏收 SSE 的网页轮询补齐最后一手与胜负。 */
    private void finishGame(Game game) {
        game.finished = true;
        game.endedAt = System.currentTimeMillis();
        finishedGames.put(game.id, game);
        games.remove(game.id, game);
    }

    /** 落库失败时把内存棋盘恢复到落子前，保证两端与服务端一致。 */
    private void rollbackMove(Game game, int x, int y, long previousTurn, long previousAction) {
        game.board[y][x] = 0;
        if (!game.moves.isEmpty()) {
            game.moves.remove(game.moves.size() - 1);
        }
        game.turnUserId = previousTurn;
        game.lastActionAt = previousAction;
    }

    private void deleteRow(long gameId) {
        try {
            gameDao.delete(gameId);
        } catch (SQLException e) {
            System.err.println("[GAME] 删除对局失败: " + e.getMessage());
        }
    }

    private static String movesJson(Game game) {
        JsonArray array = new JsonArray();
        for (int[] move : game.moves) {
            JsonObject item = new JsonObject();
            item.addProperty("x", move[0]);
            item.addProperty("y", move[1]);
            item.addProperty("u", move[2]);
            array.add(item);
        }
        return Json.toJson(array);
    }

    private void broadcast(Game game, Envelope envelope) {
        registry.push(game.blackId, envelope);
        registry.push(game.whiteId, envelope);
    }

    private Envelope event(String name, JsonObject payload) {
        payload.addProperty("event", name);
        Envelope envelope = new Envelope();
        envelope.type = MsgType.EVENT;
        envelope.ts = System.currentTimeMillis();
        envelope.data = payload;
        return envelope;
    }

    private String text(JsonObject data, String key) {
        if (data == null || !data.has(key)) {
            return null;
        }
        JsonElement element = data.get(key);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()) {
            return null;
        }
        return element.getAsString();
    }

    private Integer intValue(JsonObject data, String key) {
        Long value = longValue(data, key);
        if (value == null || value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            return null;
        }
        return value.intValue();
    }

    private Long longValue(JsonObject data, String key) {
        if (data == null || !data.has(key)) {
            return null;
        }
        JsonElement element = data.get(key);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()) {
            return null;
        }
        try {
            return element.getAsLong();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private Envelope ok(String message, JsonObject payload) {
        Envelope envelope = new Envelope();
        envelope.type = MsgType.ACK;
        envelope.ts = System.currentTimeMillis();
        envelope.code = ErrorCode.OK;
        envelope.msg = message;
        envelope.data = payload;
        return envelope;
    }

    private Envelope fail(int code, String message) {
        Envelope envelope = new Envelope();
        envelope.type = MsgType.ACK;
        envelope.ts = System.currentTimeMillis();
        envelope.code = code;
        envelope.msg = message;
        return envelope;
    }

    private Envelope dbError(String action, SQLException e) {
        System.err.println("[GAME] " + action + "失败: " + e.getMessage());
        return fail(ErrorCode.INTERNAL, "数据库错误");
    }

    private static final class Game {
        private final long id;
        private final long blackId;
        private final long whiteId;
        private final int[][] board = new int[SIZE][SIZE];
        private final List<int[]> moves = new ArrayList<>();
        private boolean started;
        private boolean finished;
        private long turnUserId;
        private long lastActionAt = System.currentTimeMillis();
        private long winnerId;
        private boolean draw;
        private String reason;
        private long endedAt;

        private Game(long id, long blackId, long whiteId) {
            this.id = id;
            this.blackId = blackId;
            this.whiteId = whiteId;
            this.turnUserId = blackId;
        }
    }
}
