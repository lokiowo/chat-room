package com.chat.server.service;

import java.security.SecureRandom;
import java.util.Random;

/**
 * 匿名名字池：八个主题，每个十个词，格式为「主题词·两位编号」。
 */
public final class AnonNames {

    private static final String[][] POOLS = {
            {"火锅", "螺蛳粉", "煎饼果子", "奶茶三分糖", "深夜泡面", "烤冷面", "糖醋排骨", "小笼包", "麻婆豆腐", "冰美式"},
            {"孙悟空", "哪吒", "二郎神", "白骨精", "土地公", "嫦娥", "猪八戒", "沙悟净", "红孩儿", "铁扇公主"},
            {"路过的猫", "加班狗", "树懒", "柯基", "仓鼠", "橘猫", "柴犬", "刺猬", "企鹅", "水獭"},
            {"神秘网友", "热心市民", "隔壁老王", "不说话的人", "潜水员", "摸鱼选手", "早八人", "夜猫子", "社恐本人", "谜语人"},
            {"台风天", "小雨转晴", "打雷了", "雾霾散去", "初雪", "晚风", "暴雨预警", "多云转晴", "彩虹", "霜降"},
            {"橡皮擦", "便利贴", "订书机", "铅笔头", "修正带", "美工刀", "荧光笔", "回形针", "文件夹", "草稿纸"},
            {"五子棋高手", "扫雷专家", "贪吃蛇", "俄罗斯方块", "超级玛丽", "魂斗罗", "植物大战僵尸", "我的世界", "塞尔达", "像素人"},
            {"扫地僧", "店小二", "镖师", "说书人", "算命先生", "客栈老板", "捕快", "侠客", "隐士", "掌门"}
    };

    private static final Random RANDOM = new SecureRandom();

    private AnonNames() {
    }

    public static String randomName() {
        String[] pool = POOLS[RANDOM.nextInt(POOLS.length)];
        String word = pool[RANDOM.nextInt(pool.length)];
        return word + "·" + String.format("%02d", 1 + RANDOM.nextInt(99));
    }

    public static int randomSeed() {
        return RANDOM.nextInt(Integer.MAX_VALUE);
    }
}
