package com.chat.server.game;

import java.util.*;

/** 牌号 0..51 按 3 到 2 排列，每四张一组，52 和 53 为小王、大王。 */
final class Landlord {
    record Play(String type, int high, int length) {
        boolean beats(Play previous) {
            if (previous == null) return true;
            if (previous.type.equals("火箭")) return false;
            if (type.equals("火箭")) return true;
            if (type.equals("炸弹") && !previous.type.equals("炸弹")) return true;
            return type.equals(previous.type) && length == previous.length && high > previous.high;
        }
    }

    static Play classify(List<Integer> cards) {
        int n = cards.size();
        if (n == 0 || n > 20 || new HashSet<>(cards).size() != n) return null;
        int[] counts = new int[15];
        for (int c : cards) {
            if (c < 0 || c > 53) return null;
            counts[c < 52 ? c / 4 : c - 39]++;
        }
        if (n == 2 && counts[13] + counts[14] == 2) return new Play("火箭", 14, 2);
        int pairs = 0, high = 0, distinct = 0;
        for (int r = 0; r < 15; r++) {
            if (counts[r] == 0) continue;
            distinct++;
            high = r;
            if (counts[r] == 2) pairs++;
        }
        if (distinct == 1) return new Play(List.of("", "单张", "对子", "三张", "炸弹").get(n), high, n);
        for (int r = 0; r < 13; r++) {
            if (counts[r] == 3 && n == 4) return new Play("三带一", r, n);
            if (counts[r] == 3 && n == 5 && pairs == 1) return new Play("三带二", r, n);
            if (counts[r] == 4 && n == 6) return new Play("四带二", r, n);
            if (counts[r] == 4 && n == 8 && pairs == 2) return new Play("四带两对", r, n);
        }
        if (high < 12) {
            int low = 0;
            while (counts[low] == 0) low++;
            if (high - low + 1 == distinct) {
                if (n >= 5 && n == distinct) return new Play("顺子", high, n);
                if (pairs >= 3 && pairs == distinct) return new Play("连对", high, n);
            }
        }
        // 优先取最长连续三张。单翅允许拆对，双翅必须是独立的对子。
        for (int k = n / 3; k >= 2; k--) {
            if (n != k * 3 && n != k * 4 && !(n == k * 5 && pairs == k)) continue;
            for (int end = 11; end >= k - 1; end--) {
                int run = 0;
                while (run < k && counts[end - run] == 3) run++;
                if (run == k) return new Play(n == k * 3 ? "飞机" : n == k * 4 ? "飞机带单" : "飞机带对", end, n);
            }
        }
        return null;
    }

    final List<List<Integer>> hands = List.of(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
    final List<Integer> kitty = new ArrayList<>();
    int turn, bids, score, leader = -1, landlord = -1, passes, winner = -1;
    List<Integer> table = List.of();
    Play last;
    String log;

    Landlord() { deal(0); }

    private void deal(int first) {
        List<Integer> deck = new ArrayList<>();
        for (int i = 0; i < 54; i++) deck.add(i);
        Collections.shuffle(deck);
        for (int i = 0; i < 3; i++) {
            hands.get(i).clear();
            hands.get(i).addAll(deck.subList(i * 17, i * 17 + 17));
        }
        kitty.clear();
        kitty.addAll(deck.subList(51, 54));
        turn = first;
        bids = 0;
        log = "每人叫分一次，最高分当地主";
    }

    void bid(int seat, int value) {
        check(turn == seat && landlord < 0, "还没轮到你叫分");
        check(value == 0 || value > score && value <= 3, "请选择更高的分数");
        if (value > 0) {
            score = value;
            leader = seat;
        }
        log = (seat + 1) + " 号" + (value == 0 ? "不叫" : "叫了 " + value + " 分");
        turn = (turn + 1) % 3;
        if (++bids < 3 && score < 3) return;
        if (score == 0) {
            deal((turn + 1) % 3);
            log = "无人叫分，已重新发牌";
            return;
        }
        turn = landlord = leader;
        hands.get(landlord).addAll(kitty);
        log = (landlord + 1) + " 号是地主，先出牌";
    }

    void play(int seat, List<Integer> cards) {
        check(turn == seat && landlord >= 0 && winner < 0, "还没轮到你出牌");
        if (cards.isEmpty()) {
            check(last != null, "领出时不能过牌");
            log = (seat + 1) + " 号不要";
            if (++passes == 2) {
                last = null;
                table = List.of();
                passes = 0;
                log = "两家不要，重新领出";
            }
        } else {
            Play play = classify(cards);
            check(play != null && hands.get(seat).containsAll(cards), "请选择有效牌型");
            check(play.beats(last), "请出同牌型的更大牌，或使用炸弹");
            hands.get(seat).removeAll(cards);
            last = play;
            table = List.copyOf(cards);
            leader = seat;
            passes = 0;
            log = (seat + 1) + " 号出了" + play.type();
            if (hands.get(seat).isEmpty()) winner = seat;
        }
        turn = (turn + 1) % 3;
    }

    private static void check(boolean valid, String message) {
        if (!valid) throw new IllegalArgumentException(message);
    }
}
