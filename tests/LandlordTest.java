package com.chat.server.game;

import java.util.*;

/** 运行 java -cp "out;..." com.chat.server.game.LandlordTest，不依赖数据库。 */
public class LandlordTest {
    private static int count;
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("check " + (count + 1));
        count++;
    }
    private static Landlord.Play shape(String expected, Integer... ids) {
        var play = Landlord.classify(Arrays.asList(ids));
        check(Objects.equals(expected, play == null ? null : play.type()));
        return play;
    }
    public static void main(String[] args) {
        var single = shape("单张", 1);
        check(shape("单张", 52).beats(single));
        check(!shape("对子", 4,5).beats(single));
        shape("三张", 1,2,3);
        shape("三带一", 1,2,3,5);
        shape("三带二", 1,2,3,5,6);
        var run = shape("顺子", 0,4,8,12,16);
        check(!shape("顺子", 4,8,12,16,20,24).beats(run));
        shape(null,32,36,40,44,48);
        shape(null,0,4,8,12,20);
        shape(null,1,1);
        shape("连对",0,1,4,5,8,9);
        shape("飞机",0,1,2,4,5,6);
        shape("飞机带单",0,1,2,4,5,6,9,13);
        shape("飞机带对",0,1,2,4,5,6,9,10,13,14);
        shape("四带二",0,1,2,3,4,8);
        shape("四带两对",0,1,2,3,4,5,8,9);
        var bomb = shape("炸弹", 0,1,2,3);
        var rocket = shape("火箭",52,53);
        check(bomb.beats(run) && rocket.beats(bomb) && !bomb.beats(rocket));
        var game = new Landlord();
        game.bid(0,0); game.bid(1,0); game.bid(2,0);
        check(game.bids == 0 && game.landlord == -1 && game.turn == 1);
        game.bid(1,1); game.bid(2,2); game.bid(0,0);
        check(game.landlord == 2 && game.turn == 2 && game.hands.get(2).size() == 20);
        check(game.hands.stream().flatMap(List::stream).distinct().count() == 54);
        game.hands.get(2).clear();game.hands.get(2).addAll(List.of(0,1,2));
        game.hands.get(0).clear();game.hands.get(0).add(4);
        game.play(2,List.of(0)); game.play(0,List.of(4));
        check(game.winner == 0 && game.winner != game.landlord);
        System.out.println("LandlordTest PASS " + count);
    }
}
