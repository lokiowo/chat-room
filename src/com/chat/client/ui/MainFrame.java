package com.chat.client.ui;

import com.chat.client.core.ChatClient;
import com.chat.client.media.VoiceClip;
import com.chat.client.voice.CallSession;
import com.chat.common.protocol.Envelope;
import com.chat.common.protocol.MsgType;
import com.chat.common.util.Config;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Ellipse2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.filechooser.FileNameExtensionFilter;

/**
 * 主窗口：左侧好友与群聊两个页签，右侧消息区。
 * 输入条只保留一个「+」，图片、手绘、表情、语音都收进弹出层。
 */
public final class MainFrame extends JFrame {

    private static final String[] STICKERS = {
            "😀", "😄", "😅", "😂", "😉", "😍", "😘", "😜",
            "🤔", "😎", "😭", "😡", "👍", "👏", "🎉", "❤️",
            "🔥", "🌙"};

    private final ChatClient client;
    private final long myId;
    private String nickname;

    private final Map<Long, JComponent> messageRows = new HashMap<>();
    private final Map<String, ImageIcon> avatarCache = new HashMap<>();
    private final java.util.Set<String> avatarLoading = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final java.util.Set<String> avatarFailed = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private final DefaultListModel<Friend> friendModel = new DefaultListModel<>();
    private final JList<Friend> friendList = new JList<>(friendModel);
    private final DefaultListModel<GroupItem> groupModel = new DefaultListModel<>();
    private final JList<GroupItem> groupList = new JList<>(groupModel);
    private final JPanel messages = new JPanel();
    private final JScrollPane messageScroll;
    private final JTextField input = new JTextField();
    private final JLabel headerLabel = new JLabel("选择一个会话开始聊天");
    private final JLabel statusLabel = new JLabel(" ");
    private final Deque<String> recentStickers = new ArrayDeque<>();

    private Friend current;
    private GroupItem currentGroup;
    private boolean refreshing;
    private GomokuDialog gameDialog;
    private CallSession pendingCall;
    private CallDialog callDialog;

    public MainFrame(ChatClient client, long myId, String nickname) {
        super("实时聊天室 · " + nickname);
        this.client = client;
        this.myId = myId;
        this.nickname = nickname;

        setDefaultCloseOperation(EXIT_ON_CLOSE);
        setSize(960, 620);
        setLocationRelativeTo(null);
        setLayout(new BorderLayout());

        messages.setLayout(new BoxLayout(messages, BoxLayout.Y_AXIS));
        messages.setBackground(new Color(0x141517));
        messages.setBorder(BorderFactory.createEmptyBorder(8, 12, 8, 12));
        JPanel scrollContent = new JPanel(new BorderLayout());
        scrollContent.setBackground(new Color(0x141517));
        scrollContent.add(messages, BorderLayout.NORTH);
        messageScroll = new JScrollPane(scrollContent);
        messageScroll.setBorder(BorderFactory.createEmptyBorder());
        messageScroll.getViewport().setBackground(new Color(0x141517));
        // 不显示滚动条，滚轮与自动滚动仍然有效
        messageScroll.setVerticalScrollBarPolicy(JScrollPane.VERTICAL_SCROLLBAR_NEVER);
        messageScroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        messageScroll.getVerticalScrollBar().setUnitIncrement(18);

        add(buildSidebar(), BorderLayout.WEST);
        add(buildChat(), BorderLayout.CENTER);

        client.setEventHandler(this::onEvent);
        client.setReconnectHandler(() -> SwingUtilities.invokeLater(() -> {
            statusLabel.setText("已重新连接");
            refreshConversations();
            Friend selected = current;
            if (selected != null) {
                openConversation(selected);
            }
        }));
        refreshConversations();
    }

    private JPanel buildSidebar() {
        JPanel side = new JPanel(new BorderLayout());
        side.setPreferredSize(new Dimension(240, 0));
        side.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 8));

        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("好友", buildFriendTab());
        tabs.addTab("群聊", buildGroupTab());
        side.add(tabs, BorderLayout.CENTER);

        JPanel south = new JPanel(new BorderLayout(0, 4));
        JButton profile = new JButton("我的资料");
        profile.addActionListener(e -> openProfile());
        south.add(profile, BorderLayout.NORTH);
        south.add(statusLabel, BorderLayout.SOUTH);
        side.add(south, BorderLayout.SOUTH);
        return side;
    }

    private JPanel buildFriendTab() {
        JPanel panel = new JPanel(new BorderLayout(0, 8));
        JButton add = new JButton("添加好友");
        add.addActionListener(e -> addFriend());
        panel.add(add, BorderLayout.NORTH);

        friendList.setCellRenderer(new FriendRenderer());
        friendList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        friendList.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting() && !refreshing && friendList.getSelectedValue() != null) {
                current = friendList.getSelectedValue();
                currentGroup = null;
                groupList.clearSelection();
                openConversation(current);
            }
        });
        panel.add(new JScrollPane(friendList), BorderLayout.CENTER);
        friendList.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                showFriendMenu(e);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                showFriendMenu(e);
            }
        });
        return panel;
    }

    private void showFriendMenu(MouseEvent event) {
        if (!event.isPopupTrigger()) {
            return;
        }
        int index = friendList.locationToIndex(event.getPoint());
        if (index < 0) {
            return;
        }
        friendList.setSelectedIndex(index);
        Friend friend = friendModel.get(index);
        JPopupMenu menu = new JPopupMenu();
        JMenuItem delete = new JMenuItem("删除好友");
        delete.addActionListener(e -> deleteFriend(friend));
        menu.add(delete);
        menu.show(friendList, event.getX(), event.getY());
    }

    private void deleteFriend(Friend friend) {
        int choice = JOptionPane.showConfirmDialog(this,
                "删除好友「" + friend.nickname + "」？", "删除好友", JOptionPane.YES_NO_OPTION);
        if (choice != JOptionPane.YES_OPTION) {
            return;
        }
        runAsync(() -> {
            JsonObject data = new JsonObject();
            data.addProperty("friendId", friend.id);
            return client.request(MsgType.FRIEND_DELETE, data);
        }, response -> {
            statusLabel.setText(response.msg);
            if (response.code == 0) {
                if (current != null && current.id == friend.id) {
                    current = null;
                    clearMessages();
                    headerLabel.setText("选择一个会话开始聊天");
                }
                refreshFriends();
            }
        });
    }

    private JPanel buildGroupTab() {
        JPanel panel = new JPanel(new BorderLayout(0, 8));
        JPanel tools = new JPanel(new GridLayout(3, 2, 6, 6));
        JButton create = new JButton("建群");
        create.addActionListener(e -> createGroup());
        JButton invite = new JButton("邀请");
        invite.addActionListener(e -> inviteToGroup());
        JButton anon = new JButton("匿名开关");
        anon.addActionListener(e -> toggleAnon());
        JButton reroll = new JButton("换身份");
        reroll.addActionListener(e -> rerollAnon());
        JButton info = new JButton("群资料");
        info.addActionListener(e -> openGroupInfo());
        JButton quit = new JButton("退群");
        quit.addActionListener(e -> quitGroup());
        tools.add(create);
        tools.add(invite);
        tools.add(anon);
        tools.add(reroll);
        tools.add(info);
        tools.add(quit);
        panel.add(tools, BorderLayout.NORTH);

        groupList.setCellRenderer(new GroupRenderer());
        groupList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        groupList.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting() && !refreshing && groupList.getSelectedValue() != null) {
                currentGroup = groupList.getSelectedValue();
                current = null;
                friendList.clearSelection();
                openGroup(currentGroup);
            }
        });
        panel.add(new JScrollPane(groupList), BorderLayout.CENTER);
        return panel;
    }

    private JPanel buildChat() {
        JPanel chat = new JPanel(new BorderLayout(0, 8));
        chat.setBackground(new Color(0x141517));
        chat.setBorder(BorderFactory.createEmptyBorder(12, 8, 12, 12));

        headerLabel.setBorder(BorderFactory.createEmptyBorder(0, 4, 4, 0));
        chat.add(headerLabel, BorderLayout.NORTH);
        chat.add(messageScroll, BorderLayout.CENTER);

        JPanel bar = new JPanel(new BorderLayout(8, 0));
        bar.setBackground(new Color(0x1B1D20));
        JButton plus = new JButton("+");
        plus.setToolTipText("图片 / 手绘 / 表情 / 语音");
        plus.setFont(plus.getFont().deriveFont(Font.PLAIN, 20f));
        plus.setBackground(new Color(0x26282D));
        plus.setForeground(new Color(0xE8EAED));
        plus.putClientProperty("JComponent.roundRect", true);
        plus.setPreferredSize(new Dimension(40, 40));
        plus.setMargin(new java.awt.Insets(0, 0, 0, 0));
        plus.addActionListener(e -> showMediaMenu(plus));
        input.setBackground(new Color(0x141517));
        input.setForeground(new Color(0xE8EAED));
        input.setCaretColor(new Color(0xE8EAED));
        input.putClientProperty("JTextField.placeholderText", "说点什么…");
        input.putClientProperty("JComponent.roundRect", true);
        input.setBorder(BorderFactory.createEmptyBorder(9, 12, 9, 12));
        input.addActionListener(e -> sendMessage());
        JButton send = new JButton("↑");
        send.setFont(send.getFont().deriveFont(Font.BOLD, 18f));
        send.setBackground(new Color(0x5FE0A6));
        send.setForeground(new Color(0x10241B));
        send.putClientProperty("JComponent.roundRect", true);
        send.setMargin(new java.awt.Insets(0, 0, 0, 0));
        send.setPreferredSize(new Dimension(44, 40));
        send.setToolTipText("发送（Enter）");
        send.setFocusable(false);
        send.addActionListener(e -> sendMessage());
        bar.add(plus, BorderLayout.WEST);
        bar.add(input, BorderLayout.CENTER);
        bar.add(send, BorderLayout.EAST);
        chat.add(bar, BorderLayout.SOUTH);
        return chat;
    }

    private void showMediaMenu(JButton anchor) {
        JPopupMenu menu = new JPopupMenu();
        JMenuItem image = new JMenuItem("图片");
        image.addActionListener(e -> chooseImage());
        JMenuItem doodle = new JMenuItem("手绘");
        doodle.addActionListener(e -> openDoodle());
        JMenuItem sticker = new JMenuItem("表情");
        sticker.addActionListener(e -> showStickers(anchor));
        JMenuItem voice = new JMenuItem("语音");
        voice.addActionListener(e -> openVoice());
        JMenuItem call = new JMenuItem("语音通话");
        call.addActionListener(e -> inviteCall());
        JMenuItem game = new JMenuItem("五子棋");
        game.addActionListener(e -> inviteGame());
        menu.add(image);
        menu.add(doodle);
        menu.addSeparator();
        menu.add(sticker);
        menu.add(voice);
        menu.add(call);
        menu.addSeparator();
        menu.add(game);
        menu.show(anchor, 0, -menu.getPreferredSize().height);
    }

    private void showStickers(JComponent anchor) {
        JPopupMenu menu = new JPopupMenu();
        JPanel grid = new JPanel(new GridLayout(0, 6, 2, 2));
        grid.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        for (String sticker : stickersInOrder()) {
            JButton button = new JButton(sticker);
            button.setFont(new Font("Segoe UI Emoji", Font.PLAIN, 22));
            button.setMargin(new java.awt.Insets(0, 2, 0, 2));
            button.setFocusPainted(false);
            button.addActionListener(e -> {
                menu.setVisible(false);
                useSticker(sticker);
            });
            grid.add(button);
        }
        menu.add(grid);
        menu.show(anchor, 0, -menu.getPreferredSize().height);
    }

    private Iterable<String> stickersInOrder() {
        java.util.List<String> ordered = new java.util.ArrayList<>(recentStickers);
        for (String sticker : STICKERS) {
            if (!ordered.contains(sticker)) {
                ordered.add(sticker);
            }
        }
        return ordered;
    }

    private void useSticker(String sticker) {
        recentStickers.remove(sticker);
        recentStickers.addFirst(sticker);
        while (recentStickers.size() > 8) {
            recentStickers.removeLast();
        }
        sendMediaRequest(current, currentGroup, "sticker", null, null, sticker);
    }

    private void chooseImage() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("选择图片");
        chooser.setFileFilter(new FileNameExtensionFilter(
                "图片 (png/jpg/gif/webp)", "png", "jpg", "jpeg", "gif", "webp"));
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        File file = chooser.getSelectedFile();
        if (file.length() > 10L * 1024 * 1024) {
            statusLabel.setText("图片不能超过 10MB");
            return;
        }
        String mime = mimeOf(file.getName());
        if (mime == null) {
            statusLabel.setText("只支持 png/jpg/gif/webp");
            return;
        }
        try {
            uploadAndSend("image", Files.readAllBytes(file.toPath()), file.getName(), mime, null);
        } catch (IOException e) {
            statusLabel.setText("读取图片失败：" + e.getMessage());
        }
    }

    private void openDoodle() {
        new DoodleDialog(this, bytes -> uploadAndSend("doodle", bytes, "doodle.png", "image/png", null))
                .setVisible(true);
    }

    private void openVoice() {
        VoiceDialog.open(this, result ->
                uploadAndSend("voice", result.wav(), "voice.wav", "audio/wav", result.durationMs()));
    }

    private void inviteGame() {
        if (current == null) {
            statusLabel.setText("先在好友会话里选择对手");
            return;
        }
        if (!current.online) {
            statusLabel.setText("对方不在线");
            return;
        }
        Friend friend = current;
        runAsync(() -> {
            JsonObject data = new JsonObject();
            data.addProperty("toUserId", friend.id);
            return client.request(MsgType.GAME_INVITE, data);
        }, response -> statusLabel.setText(response.msg));
    }

    private void openGame(JsonObject data) {
        try {
            long gameId = data.get("gameId").getAsLong();
            long blackId = data.get("blackUserId").getAsLong();
            long nextUserId = data.get("nextUserId").getAsLong();
            String blackName = data.get("blackName").getAsString();
            String whiteName = data.get("whiteName").getAsString();
            if (gameDialog != null) {
                gameDialog.dispose();
            }
            gameDialog = new GomokuDialog(this, myId, blackId, nextUserId, blackName, whiteName,
                    new GomokuDialog.Actions() {
                        @Override
                        public void move(int x, int y) {
                            sendGameMove(gameId, x, y);
                        }

                        @Override
                        public void resign() {
                            sendGameResign(gameId);
                        }
                    });
            gameDialog.setVisible(true);
        } catch (RuntimeException e) {
            statusLabel.setText("对局数据异常");
        }
    }

    private void sendGameMove(long gameId, int x, int y) {
        runAsync(() -> {
            JsonObject data = new JsonObject();
            data.addProperty("gameId", gameId);
            data.addProperty("x", x);
            data.addProperty("y", y);
            return client.request(MsgType.GAME_MOVE, data);
        }, response -> {
            if (response.code != 0) {
                statusLabel.setText("落子失败：" + response.msg);
            }
        });
    }

    private void sendGameResign(long gameId) {
        runAsync(() -> {
            JsonObject data = new JsonObject();
            data.addProperty("gameId", gameId);
            return client.request(MsgType.GAME_RESIGN, data);
        }, response -> statusLabel.setText(response.msg));
    }

    private void inviteCall() {
        if (current == null) {
            statusLabel.setText("先在好友会话里选择通话对象");
            return;
        }
        if (!current.online) {
            statusLabel.setText("对方不在线");
            return;
        }
        Friend friend = current;
        closePendingCall();
        try {
            pendingCall = new CallSession();
        } catch (Exception e) {
            statusLabel.setText("无法创建语音端口");
            return;
        }
        int port = pendingCall.localPort();
        runAsync(() -> {
            JsonObject data = new JsonObject();
            data.addProperty("toUserId", friend.id);
            data.addProperty("udpPort", port);
            return client.request(MsgType.CALL_INVITE, data);
        }, response -> {
            if (response.code != 0) {
                closePendingCall();
                statusLabel.setText(response.msg);
                return;
            }
            statusLabel.setText("正在呼叫 " + friend.nickname + "…");
        });
    }

    private void acceptCall(long callId) {
        closePendingCall();
        try {
            pendingCall = new CallSession();
        } catch (Exception e) {
            declineCall(callId);
            return;
        }
        int port = pendingCall.localPort();
        runInBackground(() -> {
            try {
                JsonObject data = new JsonObject();
                data.addProperty("callId", callId);
                data.addProperty("udpPort", port);
                client.send(MsgType.CALL_ACCEPT, data);
                SwingUtilities.invokeLater(() -> statusLabel.setText("正在接通…"));
            } catch (Exception e) {
                SwingUtilities.invokeLater(() -> statusLabel.setText("接听失败：" + e.getMessage()));
            }
        });
    }

    private void declineCall(long callId) {
        try {
            JsonObject data = new JsonObject();
            data.addProperty("callId", callId);
            client.send(MsgType.CALL_HANGUP, data);
        } catch (Exception ignored) {
            // 连接断开时由服务端超时清理
        }
    }

    private void startCall(JsonObject data) {
        long callId = data.get("callId").getAsLong();
        long callerId = data.get("callerId").getAsLong();
        String peer = callerId == myId
                ? data.get("calleeName").getAsString()
                : data.get("callerName").getAsString();
        if (pendingCall == null) {
            statusLabel.setText("通话状态异常，请重新呼叫");
            return;
        }
        try {
            pendingCall.start(client.host(), Config.getInt("udp.port", 9001), callId);
        } catch (Exception e) {
            statusLabel.setText("接通失败：" + e.getMessage());
            declineCall(callId);
            closePendingCall();
            return;
        }
        CallSession session = pendingCall;
        pendingCall = null;
        if (callDialog != null) {
            callDialog.terminate();
            callDialog = null;
        }
        callDialog = new CallDialog(this, peer, session, () -> {
            try {
                JsonObject payload = new JsonObject();
                payload.addProperty("callId", callId);
                client.send(MsgType.CALL_HANGUP, payload);
            } catch (Exception ignored) {
                // 已经断开
            }
        });
        callDialog.setVisible(true);
        statusLabel.setText("通话中");
    }

    private void endCall(JsonObject data) {
        if (callDialog != null) {
            callDialog.terminate();
            callDialog = null;
        }
        closePendingCall();
        String reason = data.has("reason") ? data.get("reason").getAsString() : "";
        statusLabel.setText(switch (reason) {
            case "declined" -> "对方已拒绝";
            case "timeout" -> "通话超时";
            default -> "通话已结束";
        });
    }

    private void closePendingCall() {
        if (pendingCall != null) {
            pendingCall.close();
            pendingCall = null;
        }
    }

    private void refreshFriends() {
        refreshConversations();
    }

    private void refreshGroups() {
        refreshConversations();
    }

    /** 一次拉齐好友与群的最后一条消息、未读数，重建两个列表。 */
    private void refreshConversations() {
        runAsync(() -> client.request(MsgType.CONV_LIST, new JsonObject()), response -> {
            if (response.code != 0) {
                statusLabel.setText(response.msg);
                return;
            }
            Long selectedFriend = current == null ? null : current.id;
            Long selectedGroup = currentGroup == null ? null : currentGroup.id;
            refreshing = true;
            try {
                friendModel.clear();
                groupModel.clear();
                for (JsonElement element : response.data.getAsJsonArray("conversations")) {
                    JsonObject json = element.getAsJsonObject();
                    int unread = json.has("unread") ? json.get("unread").getAsInt() : 0;
                    if ("friend".equals(json.get("kind").getAsString())) {
                        Friend friend = new Friend(
                                json.get("id").getAsLong(),
                                json.get("name").getAsString(),
                                json.get("online").getAsBoolean(),
                                json.has("avatarPath") && !json.get("avatarPath").isJsonNull()
                                        ? json.get("avatarPath").getAsString() : null,
                                unread);
                        friendModel.addElement(friend);
                        if (selectedFriend != null && selectedFriend == friend.id) {
                            friendList.setSelectedValue(friend, true);
                            current = friend;
                        }
                    } else {
                        GroupItem group = new GroupItem(
                                json.get("id").getAsLong(),
                                json.get("name").getAsString(),
                                json.get("anonymousEnabled").getAsBoolean(),
                                json.has("ownerId") ? json.get("ownerId").getAsLong() : 0L,
                                unread);
                        groupModel.addElement(group);
                        if (selectedGroup != null && selectedGroup == group.id) {
                            groupList.setSelectedValue(group, true);
                            currentGroup = group;
                            updateGroupHeader(group);
                        }
                    }
                }
            } finally {
                refreshing = false;
            }
        });
    }

    private void openConversation(Friend friend) {
        headerLabel.setText(friend.nickname + (friend.online ? "  · 在线" : "  · 离线"));
        clearMessages();
        runAsync(() -> {
            JsonObject data = new JsonObject();
            data.addProperty("peerId", friend.id);
            data.addProperty("beforeId", 0);
            return client.request(MsgType.CHAT_HISTORY, data);
        }, response -> {
            if (current == null || current.id != friend.id) {
                return;
            }
            if (response.code != 0) {
                appendLine("加载历史失败：" + response.msg);
                return;
            }
            JsonObject last = null;
            for (JsonElement element : response.data.getAsJsonArray("messages")) {
                last = element.getAsJsonObject();
                appendMessage(last);
            }
            if (last != null) {
                markRead(last);
            }
        });
    }

    private void openGroup(GroupItem group) {
        updateGroupHeader(group);
        clearMessages();
        runAsync(() -> {
            JsonObject data = new JsonObject();
            data.addProperty("groupId", group.id);
            data.addProperty("beforeId", 0);
            return client.request(MsgType.CHAT_HISTORY, data);
        }, response -> {
            if (currentGroup == null || currentGroup.id != group.id) {
                return;
            }
            if (response.code != 0) {
                appendLine("加载历史失败：" + response.msg);
                return;
            }
            JsonObject last = null;
            for (JsonElement element : response.data.getAsJsonArray("messages")) {
                last = element.getAsJsonObject();
                appendMessage(last);
            }
            if (last != null) {
                markRead(last);
            }
        });
    }

    private void updateGroupHeader(GroupItem group) {
        headerLabel.setText(group.name + (group.anonymousEnabled ? "  · 匿名中" : "  · 实名"));
    }

    private void sendMessage() {
        String text = input.getText().trim();
        if (text.isEmpty()) {
            return;
        }
        Friend friend = current;
        GroupItem group = currentGroup;
        if (friend == null && group == null) {
            statusLabel.setText("先选择一个会话");
            return;
        }
        input.setText("");
        runAsync(() -> {
            JsonObject data = new JsonObject();
            if (group != null) {
                data.addProperty("scope", "group");
                data.addProperty("groupId", group.id);
            } else {
                data.addProperty("toUserId", friend.id);
            }
            data.addProperty("content", text);
            return client.request(MsgType.CHAT_SEND, data);
        }, response -> {
            if (response.code != 0) {
                statusLabel.setText("发送失败：" + response.msg);
                return;
            }
            JsonObject message = response.data.getAsJsonObject("message");
            if (isOpen(friend, group)) {
                appendMessage(message);
            }
            if (group == null) {
                markRead(message);
            } else {
                refreshConversations();
            }
        });
    }

    private void uploadAndSend(String kind, byte[] data, String name, String mime, Integer durationMs) {
        Friend friend = current;
        GroupItem group = currentGroup;
        if (friend == null && group == null) {
            statusLabel.setText("先选择一个会话");
            return;
        }
        statusLabel.setText("上传中…");
        runInBackground(() -> {
            try {
                String path = client.upload(data, name, mime);
                SwingUtilities.invokeLater(() -> {
                    statusLabel.setText(" ");
                    sendMediaRequest(friend, group, kind, path, durationMs, null);
                });
            } catch (Exception e) {
                SwingUtilities.invokeLater(() -> statusLabel.setText("上传失败：" + e.getMessage()));
            }
        });
    }

    private void sendMediaRequest(Friend friend, GroupItem group, String kind,
                                  String mediaPath, Integer durationMs, String content) {
        if (friend == null && group == null) {
            statusLabel.setText("先选择一个会话");
            return;
        }
        runAsync(() -> {
            JsonObject data = new JsonObject();
            if (group != null) {
                data.addProperty("scope", "group");
                data.addProperty("groupId", group.id);
            } else {
                data.addProperty("toUserId", friend.id);
            }
            data.addProperty("kind", kind);
            if (mediaPath != null) {
                data.addProperty("mediaPath", mediaPath);
            }
            if (durationMs != null) {
                data.addProperty("durationMs", durationMs);
            }
            if (content != null) {
                data.addProperty("content", content);
            }
            return client.request(MsgType.CHAT_SEND, data);
        }, response -> {
            if (response.code != 0) {
                statusLabel.setText("发送失败：" + response.msg);
                return;
            }
            JsonObject message = response.data.getAsJsonObject("message");
            if (isOpen(friend, group)) {
                appendMessage(message);
            }
            if (group == null) {
                markRead(message);
            } else {
                refreshConversations();
            }
        });
    }

    private boolean isOpen(Friend friend, GroupItem group) {
        if (group != null) {
            return currentGroup != null && currentGroup.id == group.id;
        }
        return friend != null && current != null && current.id == friend.id;
    }

    private void onEvent(Envelope envelope) {
        if (envelope.data == null || !envelope.data.has("event")) {
            return;
        }
        String event = envelope.data.get("event").getAsString();
        SwingUtilities.invokeLater(() -> {
            switch (event) {
                case "CHAT_NEW" -> {
                    JsonObject message = envelope.data.getAsJsonObject("message");
                    Long groupId = message.has("groupId") && !message.get("groupId").isJsonNull()
                            ? message.get("groupId").getAsLong() : null;
                    if (groupId != null) {
                        if (currentGroup != null && currentGroup.id == groupId) {
                            appendMessage(message);
                            markRead(message);
                        } else {
                            refreshConversations();
                            setTitle("实时聊天室 · " + nickname + "（群消息）");
                        }
                    } else if (current != null && message.has("senderId")
                            && current.id == message.get("senderId").getAsLong()) {
                        appendMessage(message);
                        markRead(message);
                    } else {
                        refreshConversations();
                        setTitle("实时聊天室 · " + nickname + "（有新消息）");
                    }
                }
                case "PRESENCE" -> updatePresence(
                        envelope.data.get("userId").getAsLong(),
                        envelope.data.get("online").getAsBoolean());
                case "FRIEND_REQUEST" -> {
                    JsonObject user = envelope.data.getAsJsonObject("user");
                    int choice = JOptionPane.showConfirmDialog(this,
                            user.get("nickname").getAsString() + " 请求加你为好友，同意吗？",
                            "好友申请", JOptionPane.YES_NO_OPTION);
                    handleFriendRequest(user.get("id").getAsLong(), choice == JOptionPane.YES_OPTION);
                }
                case "FRIEND_ACCEPT" -> {
                    statusLabel.setText("好友关系已建立");
                    refreshFriends();
                }
                case "GROUP_INVITE" -> {
                    statusLabel.setText("你被邀请加入群聊");
                    refreshGroups();
                }
                case "ANON_STATE" -> {
                    boolean enabled = envelope.data.get("enabled").getAsBoolean();
                    long groupId = envelope.data.get("groupId").getAsLong();
                    if (currentGroup != null && currentGroup.id == groupId) {
                        currentGroup = new GroupItem(currentGroup.id, currentGroup.name,
                                enabled, currentGroup.ownerId, currentGroup.unread);
                        updateGroupHeader(currentGroup);
                    }
                    refreshGroups();
                }
                case "GAME_INVITE" -> {
                    String fromName = envelope.data.get("fromName").getAsString();
                    long gameId = envelope.data.get("gameId").getAsLong();
                    int choice = JOptionPane.showConfirmDialog(this,
                            fromName + " 邀请你下五子棋，接受吗？", "五子棋", JOptionPane.YES_NO_OPTION);
                    JsonObject reply = new JsonObject();
                    reply.addProperty("gameId", gameId);
                    try {
                        client.send(choice == JOptionPane.YES_OPTION
                                ? MsgType.GAME_ACCEPT : MsgType.GAME_DECLINE, reply);
                    } catch (Exception ignored) {
                        // 连接断开时邀请自动超时
                    }
                }
                case "GAME_START" -> openGame(envelope.data);
                case "GAME_MOVE" -> {
                    if (gameDialog != null) {
                        gameDialog.applyMove(
                                envelope.data.get("x").getAsInt(),
                                envelope.data.get("y").getAsInt(),
                                envelope.data.get("userId").getAsLong(),
                                envelope.data.get("nextUserId").getAsLong());
                    }
                }
                case "GAME_END" -> {
                    if (gameDialog != null) {
                        JsonObject data = envelope.data;
                        int x = data.has("x") && !data.get("x").isJsonNull() ? data.get("x").getAsInt() : -1;
                        int y = data.has("y") && !data.get("y").isJsonNull() ? data.get("y").getAsInt() : -1;
                        long userId = data.has("userId") ? data.get("userId").getAsLong() : -1L;
                        long winnerId = data.has("winnerId") ? data.get("winnerId").getAsLong() : 0L;
                        boolean draw = data.has("draw") && data.get("draw").getAsBoolean();
                        String reason = data.has("reason") ? data.get("reason").getAsString() : "";
                        gameDialog.finish(x, y, userId, winnerId, draw, reason);
                    }
                }
                case "GAME_DECLINE" -> statusLabel.setText("对方拒绝或邀请已超时");
                case "CALL_INVITE" -> {
                    long callId = envelope.data.get("callId").getAsLong();
                    String fromName = envelope.data.get("fromName").getAsString();
                    int choice = JOptionPane.showConfirmDialog(this,
                            fromName + " 请求语音通话，接听吗？", "语音通话", JOptionPane.YES_NO_OPTION);
                    if (choice == JOptionPane.YES_OPTION) {
                        acceptCall(callId);
                    } else {
                        declineCall(callId);
                    }
                }
                case "CALL_ACCEPTED" -> startCall(envelope.data);
                case "CALL_END" -> endCall(envelope.data);
                case "KICKED" -> {
                    String reason = envelope.data.has("reason")
                            ? envelope.data.get("reason").getAsString() : "账号已在其他设备登录";
                    JOptionPane.showMessageDialog(this, reason, "提示", JOptionPane.WARNING_MESSAGE);
                    dispose();
                }
                case "MESSAGE_RECALL" -> {
                    if (envelope.data.has("messageId") && !envelope.data.get("messageId").isJsonNull()) {
                        markRecalled(envelope.data.get("messageId").getAsLong());
                        refreshConversations();
                    }
                }
                case "FRIEND_REMOVE" -> {
                    long userId = envelope.data.get("userId").getAsLong();
                    if (current != null && current.id == userId) {
                        current = null;
                        clearMessages();
                        headerLabel.setText("选择一个会话开始聊天");
                    }
                    statusLabel.setText("对方已将你删除好友");
                    refreshFriends();
                }
                case "GROUP_DISMISS" -> {
                    long groupId = envelope.data.get("groupId").getAsLong();
                    if (currentGroup != null && currentGroup.id == groupId) {
                        currentGroup = null;
                        clearMessages();
                        headerLabel.setText("选择一个会话开始聊天");
                    }
                    statusLabel.setText("群已解散");
                    refreshGroups();
                }
                case "GROUP_MEMBER_QUIT" -> refreshGroups();
                default -> {
                }
            }
        });
    }

    private void addFriend() {
        String keyword = JOptionPane.showInputDialog(this, "输入对方的用户名或昵称");
        if (keyword == null || keyword.isBlank()) {
            return;
        }
        runAsync(() -> {
            JsonObject data = new JsonObject();
            data.addProperty("keyword", keyword.trim());
            return client.request(MsgType.FRIEND_SEARCH, data);
        }, response -> {
            if (response.code != 0) {
                statusLabel.setText(response.msg);
                return;
            }
            JsonArray users = response.data.getAsJsonArray("users");
            if (users.isEmpty()) {
                statusLabel.setText("没有找到用户");
                return;
            }
            JsonObject user = users.get(0).getAsJsonObject();
            if (user.get("relation").getAsInt() == 1) {
                statusLabel.setText("你们已经是好友");
                return;
            }
            int choice = JOptionPane.showConfirmDialog(this,
                    "向 " + user.get("nickname").getAsString() + " 发送好友申请？",
                    "确认", JOptionPane.YES_NO_OPTION);
            if (choice == JOptionPane.YES_OPTION) {
                sendFriendRequest(user.get("id").getAsLong());
            }
        });
    }

    private void sendFriendRequest(long targetId) {
        runAsync(() -> {
            JsonObject data = new JsonObject();
            data.addProperty("toUserId", targetId);
            return client.request(MsgType.FRIEND_REQUEST, data);
        }, response -> statusLabel.setText(response.msg));
    }

    private void handleFriendRequest(long fromId, boolean accept) {
        runAsync(() -> {
            JsonObject data = new JsonObject();
            data.addProperty("fromUserId", fromId);
            data.addProperty("accept", accept);
            return client.request(MsgType.FRIEND_HANDLE, data);
        }, response -> {
            statusLabel.setText(response.msg);
            if (accept) {
                refreshFriends();
            }
        });
    }

    private void createGroup() {
        String name = JOptionPane.showInputDialog(this, "群名称");
        if (name == null || name.isBlank()) {
            return;
        }
        runAsync(() -> {
            JsonObject data = new JsonObject();
            data.addProperty("name", name.trim());
            return client.request(MsgType.GROUP_CREATE, data);
        }, response -> {
            statusLabel.setText(response.msg);
            refreshGroups();
        });
    }

    private void inviteToGroup() {
        if (currentGroup == null) {
            statusLabel.setText("先在群聊页签选择群");
            return;
        }
        String keyword = JOptionPane.showInputDialog(this, "要邀请的用户名");
        if (keyword == null || keyword.isBlank()) {
            return;
        }
        GroupItem group = currentGroup;
        runAsync(() -> {
            JsonObject data = new JsonObject();
            data.addProperty("keyword", keyword.trim());
            return client.request(MsgType.FRIEND_SEARCH, data);
        }, response -> {
            if (response.code != 0 || response.data.getAsJsonArray("users").isEmpty()) {
                statusLabel.setText("没有找到用户");
                return;
            }
            long userId = response.data.getAsJsonArray("users").get(0)
                    .getAsJsonObject().get("id").getAsLong();
            runAsync(() -> {
                JsonObject data = new JsonObject();
                data.addProperty("groupId", group.id);
                data.addProperty("userId", userId);
                return client.request(MsgType.GROUP_INVITE, data);
            }, inviteResponse -> statusLabel.setText(inviteResponse.msg));
        });
    }

    private void toggleAnon() {
        if (currentGroup == null) {
            statusLabel.setText("先在群聊页签选择群");
            return;
        }
        boolean enabled = !currentGroup.anonymousEnabled;
        long groupId = currentGroup.id;
        runAsync(() -> {
            JsonObject data = new JsonObject();
            data.addProperty("groupId", groupId);
            data.addProperty("enabled", enabled);
            return client.request(MsgType.ANON_TOGGLE, data);
        }, response -> {
            statusLabel.setText(response.msg);
            refreshGroups();
        });
    }

    private void rerollAnon() {
        if (currentGroup == null) {
            statusLabel.setText("先在群聊页签选择群");
            return;
        }
        long groupId = currentGroup.id;
        runAsync(() -> {
            JsonObject data = new JsonObject();
            data.addProperty("groupId", groupId);
            return client.request(MsgType.ANON_REROLL, data);
        }, response -> {
            if (response.code == 0 && response.data != null) {
                statusLabel.setText("新身份：" + response.data.get("anonName").getAsString());
            } else {
                statusLabel.setText(response.msg);
            }
        });
    }

    private void openGroupInfo() {
        if (currentGroup == null) {
            statusLabel.setText("先在群聊页签选择群");
            return;
        }
        GroupItem group = currentGroup;
        runAsync(() -> {
            JsonObject data = new JsonObject();
            data.addProperty("groupId", group.id);
            return client.request(MsgType.GROUP_INFO, data);
        }, response -> {
            if (response.code != 0) {
                statusLabel.setText(response.msg);
                return;
            }
            showGroupInfoDialog(group, response.data);
        });
    }

    private void showGroupInfoDialog(GroupItem group, JsonObject data) {
        JsonObject info = data.getAsJsonObject("group");
        JsonArray members = data.getAsJsonArray("members");
        StringBuilder html = new StringBuilder("<html><table cellspacing='4'>");
        for (JsonElement element : members) {
            JsonObject member = element.getAsJsonObject();
            int role = member.get("role").getAsInt();
            boolean online = member.get("online").getAsBoolean();
            html.append("<tr><td>").append(escapeHtml(member.get("nickname").getAsString()))
                    .append("</td><td>").append(role == 2 ? "群主" : "成员")
                    .append("</td><td>").append(online ? "在线" : "离线")
                    .append("</td></tr>");
        }
        html.append("</table></html>");

        JDialog dialog = new JDialog(this, "群资料 · " + group.name, true);
        dialog.setLayout(new BorderLayout(0, 10));
        JLabel label = new JLabel(html.toString());
        label.setBorder(BorderFactory.createEmptyBorder(12, 16, 4, 16));
        JScrollPane scroll = new JScrollPane(label);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        dialog.add(scroll, BorderLayout.CENTER);

        JPanel bottom = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        bottom.setBorder(BorderFactory.createEmptyBorder(0, 12, 12, 12));
        long ownerId = info.has("ownerId") ? info.get("ownerId").getAsLong() : group.ownerId;
        if (ownerId == myId) {
            JButton dismiss = new JButton("解散群");
            dismiss.addActionListener(e -> {
                dialog.dispose();
                dismissGroup(group);
            });
            bottom.add(dismiss);
        }
        JButton close = new JButton("关闭");
        close.addActionListener(e -> dialog.dispose());
        bottom.add(close);
        dialog.add(bottom, BorderLayout.SOUTH);

        dialog.setSize(380, 440);
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }

    private void quitGroup() {
        if (currentGroup == null) {
            statusLabel.setText("先在群聊页签选择群");
            return;
        }
        GroupItem group = currentGroup;
        int choice = JOptionPane.showConfirmDialog(this,
                "退出群「" + group.name + "」？", "退群", JOptionPane.YES_NO_OPTION);
        if (choice != JOptionPane.YES_OPTION) {
            return;
        }
        runAsync(() -> {
            JsonObject data = new JsonObject();
            data.addProperty("groupId", group.id);
            return client.request(MsgType.GROUP_QUIT, data);
        }, response -> {
            statusLabel.setText(response.msg);
            if (response.code == 0) {
                clearCurrentGroup(group.id);
                refreshGroups();
            }
        });
    }

    private void dismissGroup(GroupItem group) {
        int choice = JOptionPane.showConfirmDialog(this,
                "解散群「" + group.name + "」？所有成员都会被移出。", "解散群", JOptionPane.YES_NO_OPTION);
        if (choice != JOptionPane.YES_OPTION) {
            return;
        }
        runAsync(() -> {
            JsonObject data = new JsonObject();
            data.addProperty("groupId", group.id);
            return client.request(MsgType.GROUP_DISMISS, data);
        }, response -> {
            statusLabel.setText(response.msg);
            if (response.code == 0) {
                clearCurrentGroup(group.id);
                refreshGroups();
            }
        });
    }

    private void clearCurrentGroup(long groupId) {
        if (currentGroup != null && currentGroup.id == groupId) {
            currentGroup = null;
            clearMessages();
            headerLabel.setText("选择一个会话开始聊天");
        }
    }

    private void openProfile() {
        ProfileDialog.Result result = ProfileDialog.show(this, nickname);
        if (result == null) {
            return;
        }
        runInBackground(() -> {
            try {
                String avatar = null;
                if (result.avatarBytes() != null) {
                    avatar = client.upload(result.avatarBytes(), result.avatarName(), result.avatarMime());
                }
                JsonObject data = new JsonObject();
                if (result.nickname() != null && !result.nickname().isBlank()) {
                    data.addProperty("nickname", result.nickname().trim());
                }
                if (result.signature() != null && !result.signature().isBlank()) {
                    data.addProperty("signature", result.signature().trim());
                }
                if (avatar != null) {
                    data.addProperty("avatarPath", avatar);
                }
                Envelope response = client.request(MsgType.PROFILE_UPDATE, data);
                SwingUtilities.invokeLater(() -> {
                    if (response.code != 0) {
                        statusLabel.setText(response.msg);
                        return;
                    }
                    nickname = response.data.getAsJsonObject("user").get("nickname").getAsString();
                    setTitle("实时聊天室 · " + nickname);
                    statusLabel.setText("资料已更新");
                });
            } catch (Exception e) {
                SwingUtilities.invokeLater(() -> statusLabel.setText("更新失败：" + e.getMessage()));
            }
        });
    }

    private void updatePresence(long userId, boolean online) {        for (int i = 0; i < friendModel.size(); i++) {
            Friend friend = friendModel.get(i);
            if (friend.id == userId) {
                Friend updated = new Friend(friend.id, friend.nickname, online,
                        friend.avatarPath, friend.unread);
                friendModel.set(i, updated);
                if (current != null && current.id == userId) {
                    current = updated;
                    headerLabel.setText(updated.nickname + (online ? "  · 在线" : "  · 离线"));
                }
            }
        }
    }

    private void markRead(JsonObject message) {
        try {
            JsonObject data = new JsonObject();
            data.addProperty("convKey", message.get("convKey").getAsString());
            data.addProperty("lastMessageId", message.get("id").getAsLong());
            client.send(MsgType.CHAT_READ, data);
            refreshConversations();
        } catch (Exception ignored) {
            // 已读上报失败不影响聊天
        }
    }

    private void appendMessage(JsonObject message) {
        if (message.has("id") && !message.get("id").isJsonNull()
                && messageRows.containsKey(message.get("id").getAsLong())) {
            return;
        }
        if (message.has("recalled") && message.get("recalled").getAsBoolean()) {
            appendLine("已撤回一条消息");
            return;
        }
        long senderId = message.has("senderId") && !message.get("senderId").isJsonNull()
                ? message.get("senderId").getAsLong() : -1L;
        boolean mine = senderId == myId
                || (message.has("mine") && !message.get("mine").isJsonNull()
                && message.get("mine").getAsBoolean());
        String kind = message.has("kind") && !message.get("kind").isJsonNull()
                ? message.get("kind").getAsString() : "text";
        String who = message.has("displayName") && !message.get("displayName").isJsonNull()
                ? message.get("displayName").getAsString()
                : (mine ? nickname : (current == null ? "对方" : current.nickname));
        long createdAt = message.has("createdAt") && !message.get("createdAt").isJsonNull()
                ? message.get("createdAt").getAsLong() : System.currentTimeMillis();

        JComponent bubble = switch (kind) {
            case "image", "doodle" -> imageBubble(message);
            case "sticker" -> stickerBubble(contentOf(message));
            case "voice" -> voiceBubble(message);
            default -> textBubble(contentOf(message), mine);
        };

        JPanel column = new JPanel();
        column.setLayout(new BoxLayout(column, BoxLayout.Y_AXIS));
        column.setOpaque(false);

        JLabel meta = new JLabel(who + " · " + new SimpleDateFormat("HH:mm").format(new Date(createdAt)));
        meta.setFont(meta.getFont().deriveFont(11f));
        meta.setForeground(new Color(0x9AA0A6));
        meta.setAlignmentX(LEFT_ALIGNMENT);
        bubble.setAlignmentX(LEFT_ALIGNMENT);
        column.add(meta);
        column.add(Box.createVerticalStrut(2));
        column.add(bubble);

        JLabel avatar = messageAvatarLabel(message, who, 26);
        avatar.setAlignmentY(TOP_ALIGNMENT);

        JPanel stack = new JPanel();
        stack.setLayout(new BoxLayout(stack, BoxLayout.X_AXIS));
        stack.setOpaque(false);
        if (mine) {
            stack.add(column);
            stack.add(Box.createHorizontalStrut(6));
            stack.add(avatar);
        } else {
            stack.add(avatar);
            stack.add(Box.createHorizontalStrut(6));
            stack.add(column);
        }
        attachMessageMenu(stack, message, mine, contentOf(message));

        JPanel align = new JPanel(new FlowLayout(mine ? FlowLayout.RIGHT : FlowLayout.LEFT, 0, 0));
        align.setOpaque(false);
        align.add(stack);

        JPanel row = new JPanel(new BorderLayout());
        row.setOpaque(false);
        row.setBorder(BorderFactory.createEmptyBorder(3, 0, 3, 0));
        row.add(align, BorderLayout.CENTER);
        row.setAlignmentX(LEFT_ALIGNMENT);
        // BoxLayout 会按最大高度压缩，这里放到上限避免气泡被裁掉
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, Integer.MAX_VALUE));

        messages.add(row);
        if (message.has("id") && !message.get("id").isJsonNull()) {
            messageRows.put(message.get("id").getAsLong(), row);
        }
        messages.revalidate();
        messages.repaint();
        scrollToBottom();
    }

    /** 右键菜单：复制、转发；自己的消息可以撤回。 */
    private void attachMessageMenu(JComponent target, JsonObject message, boolean mine, String content) {
        JPopupMenu menu = new JPopupMenu();
        if (!content.isBlank()) {
            JMenuItem copy = new JMenuItem("复制");
            copy.addActionListener(e -> {
                java.awt.Toolkit.getDefaultToolkit().getSystemClipboard()
                        .setContents(new java.awt.datatransfer.StringSelection(content), null);
                statusLabel.setText("已复制");
            });
            menu.add(copy);
        }
        JMenuItem forward = new JMenuItem("转发…");
        forward.addActionListener(e -> forwardMessage(message));
        menu.add(forward);
        if (mine && message.has("id") && !message.get("id").isJsonNull()) {
            long messageId = message.get("id").getAsLong();
            JMenuItem recall = new JMenuItem("撤回");
            recall.addActionListener(e -> recallMessage(messageId));
            menu.add(recall);
        }
        if (menu.getComponentCount() == 0) {
            return;
        }
        MouseAdapter trigger = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                maybeShow(e);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                maybeShow(e);
            }

            private void maybeShow(MouseEvent e) {
                if (e.isPopupTrigger()) {
                    menu.show(e.getComponent(), e.getX(), e.getY());
                }
            }
        };
        attachPopup(target, trigger);
    }

    /** 把同一个右键菜单挂到气泡内的图片、语音按钮等子组件上。 */
    private static void attachPopup(Component component, MouseAdapter trigger) {
        component.addMouseListener(trigger);
        if (component instanceof Container container) {
            for (Component child : container.getComponents()) {
                attachPopup(child, trigger);
            }
        }
    }

    /** 转发：交给服务端校验原消息与目标后重新发送，媒体不重复上传。 */
    private void forwardMessage(JsonObject message) {
        if (!message.has("id") || message.get("id").isJsonNull()) {
            statusLabel.setText("这条消息暂时无法转发");
            return;
        }
        long messageId = message.get("id").getAsLong();
        List<Object> targets = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (int i = 0; i < friendModel.size(); i++) {
            Friend friend = friendModel.get(i);
            targets.add(friend);
            labels.add("好友 · " + friend.nickname + "（#" + friend.id + "）");
        }
        for (int i = 0; i < groupModel.size(); i++) {
            GroupItem group = groupModel.get(i);
            targets.add(group);
            labels.add("群聊 · " + group.name + "（#" + group.id + "）");
        }
        if (targets.isEmpty()) {
            statusLabel.setText("还没有可以转发的会话");
            return;
        }
        Object choice = JOptionPane.showInputDialog(this, "转发到", "转发",
                JOptionPane.QUESTION_MESSAGE, null, labels.toArray(), labels.get(0));
        if (choice == null) {
            return;
        }
        int index = labels.indexOf(String.valueOf(choice));
        if (index < 0) {
            return;
        }
        Object target = targets.get(index);
        Friend friendTarget = target instanceof Friend friend ? friend : null;
        GroupItem groupTarget = target instanceof GroupItem group ? group : null;
        runAsync(() -> {
            JsonObject data = new JsonObject();
            data.addProperty("messageId", messageId);
            if (groupTarget != null) {
                data.addProperty("groupId", groupTarget.id);
            } else if (friendTarget != null) {
                data.addProperty("toUserId", friendTarget.id);
            }
            return client.request(MsgType.CHAT_FORWARD, data);
        }, response -> {
            if (response.code != 0) {
                statusLabel.setText("转发失败：" + response.msg);
                return;
            }
            JsonObject forwarded = response.data.getAsJsonObject("message");
            if (isOpen(friendTarget, groupTarget)) {
                appendMessage(forwarded);
            }
            statusLabel.setText("已转发");
            refreshConversations();
        });
    }

    private void recallMessage(long messageId) {
        int choice = JOptionPane.showConfirmDialog(this, "撤回这条消息？", "撤回", JOptionPane.YES_NO_OPTION);
        if (choice != JOptionPane.YES_OPTION) {
            return;
        }
        runAsync(() -> {
            JsonObject data = new JsonObject();
            data.addProperty("messageId", messageId);
            return client.request(MsgType.CHAT_RECALL, data);
        }, response -> statusLabel.setText(response.msg));
    }

    /** 把消息气泡原位替换成灰色提示。 */
    private void markRecalled(long messageId) {
        JComponent row = messageRows.remove(messageId);
        if (row == null) {
            return;
        }
        int index = messages.getComponentZOrder(row);
        messages.remove(index);
        messages.add(systemLine("已撤回一条消息"), index);
        messages.revalidate();
        messages.repaint();
    }

    private JComponent textBubble(String text, boolean mine) {
        String html = "<html><body style='width:340px'>"
                + escapeHtml(text).replace("\n", "<br>") + "</body></html>";
        return new BubbleLabel(html,
                mine ? new Color(0x5FE0A6) : new Color(0x26282D),
                mine ? new Color(0x10241B) : new Color(0xE8EAED));
    }

    private JComponent stickerBubble(String sticker) {
        JLabel label = new JLabel(sticker);
        label.setFont(new Font("Segoe UI Emoji", Font.PLAIN, 36));
        label.setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 6));
        return label;
    }

    private JComponent imageBubble(JsonObject message) {
        String path = message.has("mediaPath") && !message.get("mediaPath").isJsonNull()
                ? message.get("mediaPath").getAsString() : null;
        JLabel label = new JLabel(path == null ? "图片已失效" : "图片加载中…");
        label.setOpaque(true);
        label.setBackground(new Color(0x26282D));
        label.setForeground(new Color(0xE8EAED));
        label.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));
        if (path == null) {
            return label;
        }
        label.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        runInBackground(() -> {
            try {
                byte[] bytes = client.download(path);
                BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
                if (image == null) {
                    throw new IOException("不是有效图片");
                }
                ImageIcon icon = new ImageIcon(scaleImage(image, 260, 200));
                SwingUtilities.invokeLater(() -> {
                    label.setText(null);
                    label.setIcon(icon);
                    label.addMouseListener(new MouseAdapter() {
                        @Override
                        public void mouseClicked(MouseEvent e) {
                            showImage(image);
                        }
                    });
                    messages.revalidate();
                });
            } catch (Exception e) {
                SwingUtilities.invokeLater(() -> label.setText("图片加载失败"));
            }
        });
        return label;
    }

    private JComponent voiceBubble(JsonObject message) {
        String path = message.has("mediaPath") && !message.get("mediaPath").isJsonNull()
                ? message.get("mediaPath").getAsString() : null;
        int duration = message.has("durationMs") && !message.get("durationMs").isJsonNull()
                ? message.get("durationMs").getAsInt() : 0;
        boolean mine = message.has("senderId") && !message.get("senderId").isJsonNull()
                && message.get("senderId").getAsLong() == myId;
        JButton play = new JButton("▶ " + String.format("%.1f", duration / 1000.0) + "″");
        play.setFocusPainted(false);
        play.setBackground(mine ? new Color(0x5FE0A6) : new Color(0x26282D));
        play.setForeground(mine ? new Color(0x10241B) : new Color(0xE8EAED));
        play.putClientProperty("JComponent.roundRect", true);
        play.addActionListener(e -> {
            if (path == null) {
                statusLabel.setText("语音已失效");
                return;
            }
            play.setEnabled(false);
            runInBackground(() -> {
                try {
                    VoiceClip.play(client.download(path));
                } catch (Exception ex) {
                    SwingUtilities.invokeLater(() -> statusLabel.setText("播放失败：" + ex.getMessage()));
                } finally {
                    SwingUtilities.invokeLater(() -> play.setEnabled(true));
                }
            });
        });
        return play;
    }

    private void showImage(BufferedImage image) {
        Dimension screen = Toolkit.getDefaultToolkit().getScreenSize();
        BufferedImage scaled = scaleImage(image,
                (int) (screen.width * 0.8), (int) (screen.height * 0.8));
        JDialog dialog = new JDialog(this, "图片", true);
        dialog.add(new JLabel(new ImageIcon(scaled)));
        dialog.pack();
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }

    private void clearMessages() {
        messageRows.clear();
        messages.removeAll();
        messages.revalidate();
        messages.repaint();
    }

    private JLabel systemLine(String line) {
        JLabel label = new JLabel(line);
        label.setFont(label.getFont().deriveFont(12f));
        label.setForeground(new Color(0x8A8F98));
        label.setAlignmentX(LEFT_ALIGNMENT);
        label.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        return label;
    }

    private void appendLine(String line) {
        messages.add(systemLine(line));
        messages.revalidate();
        scrollToBottom();
    }

    private void scrollToBottom() {
        SwingUtilities.invokeLater(() -> {
            JScrollBar bar = messageScroll.getVerticalScrollBar();
            bar.setValue(bar.getMaximum());
        });
    }

    private static String contentOf(JsonObject message) {
        if (!message.has("content") || message.get("content").isJsonNull()) {
            return "";
        }
        return message.get("content").getAsString();
    }

    private static String escapeHtml(String text) {
        return text.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    private static String mimeOf(String name) {
        String lower = name.toLowerCase();
        if (lower.endsWith(".png")) {
            return "image/png";
        }
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        if (lower.endsWith(".gif")) {
            return "image/gif";
        }
        if (lower.endsWith(".webp")) {
            return "image/webp";
        }
        return null;
    }

    private static BufferedImage scaleImage(BufferedImage source, int maxWidth, int maxHeight) {
        double scale = Math.min(1.0, Math.min(
                (double) maxWidth / source.getWidth(), (double) maxHeight / source.getHeight()));
        int width = Math.max(1, (int) Math.round(source.getWidth() * scale));
        int height = Math.max(1, (int) Math.round(source.getHeight() * scale));
        BufferedImage target = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = target.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.drawImage(source, 0, 0, width, height, null);
        g.dispose();
        return target;
    }

    private void runAsync(Callable<Envelope> task, Consumer<Envelope> onSuccess) {
        new Thread(() -> {
            try {
                Envelope response = task.call();
                SwingUtilities.invokeLater(() -> onSuccess.accept(response));
            } catch (Exception e) {
                SwingUtilities.invokeLater(() -> statusLabel.setText("操作失败：" + e.getMessage()));
            }
        }, "ui-worker").start();
    }

    private void runInBackground(Runnable task) {
        Thread thread = new Thread(task, "ui-media");
        thread.setDaemon(true);
        thread.start();
    }

    /** 列表头像：有图异步下载并缓存，无图用首字彩色圆。 */
    private ImageIcon avatarIcon(String path, int size) {
        if (path == null || path.isBlank()) {
            return null;
        }
        String key = path + "@" + size;
        if (avatarFailed.contains(key)) {
            return null;
        }
        ImageIcon cached = avatarCache.get(key);
        if (cached != null) {
            return cached;
        }
        if (avatarLoading.add(key)) {
            runInBackground(() -> {
                try {
                    byte[] bytes = client.download(path);
                    if (bytes == null || bytes.length > 2 * 1024 * 1024) {
                        avatarFailed.add(key);
                        return;
                    }
                    BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
                    if (image == null) {
                        avatarFailed.add(key);
                        return;
                    }
                    ImageIcon icon = new ImageIcon(roundAvatar(image, size));
                    SwingUtilities.invokeLater(() -> {
                        avatarCache.put(key, icon);
                        applyAvatar(messages, key, icon);
                        friendList.repaint();
                    });
                } catch (Exception ignored) {
                    avatarFailed.add(key);
                } finally {
                    avatarLoading.remove(key);
                }
            });
        }
        return null;
    }

    private static BufferedImage roundAvatar(BufferedImage source, int size) {
        BufferedImage target = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = target.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setClip(new Ellipse2D.Float(0, 0, size, size));
        g.drawImage(source, 0, 0, size, size, null);
        g.dispose();
        return target;
    }

    private static ImageIcon letterAvatar(String name, int size) {
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        int safe = Math.abs(name.hashCode()) % 360;
        g.setColor(Color.getHSBColor(safe / 360f, 0.42f, 0.46f));
        g.fillOval(0, 0, size, size);
        String letter = name.isEmpty() ? "?" : new String(Character.toChars(name.codePointAt(0)));
        g.setColor(Color.WHITE);
        g.setFont(new Font("SansSerif", Font.BOLD, Math.max(10, size / 2)));
        FontMetrics metrics = g.getFontMetrics();
        int x = (size - metrics.stringWidth(letter)) / 2;
        int y = (size - metrics.getHeight()) / 2 + metrics.getAscent();
        g.drawString(letter, x, y);
        g.dispose();
        return new ImageIcon(image);
    }

    /** 头像下载完成后，把已有消息里的占位图标替换成真实头像。 */
    private static void applyAvatar(Component component, String key, ImageIcon icon) {
        if (component instanceof JLabel label && key.equals(label.getClientProperty("avatarKey"))) {
            label.setIcon(icon);
        }
        if (component instanceof Container container) {
            for (Component child : container.getComponents()) {
                applyAvatar(child, key, icon);
            }
        }
    }

    private JLabel messageAvatarLabel(JsonObject message, String who, int size) {
        JLabel label = new JLabel();
        String path = message.has("avatarPath") && !message.get("avatarPath").isJsonNull()
                ? message.get("avatarPath").getAsString() : null;
        if (path != null) {
            String key = path + "@" + size;
            label.putClientProperty("avatarKey", key);
            ImageIcon icon = avatarIcon(path, size);
            label.setIcon(icon != null ? icon : letterAvatar(who, size));
        } else {
            label.setIcon(letterAvatar(who, size));
        }
        return label;
    }

    private final class FriendRenderer extends DefaultListCellRenderer {
        @Override
        public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                      boolean selected, boolean focused) {
            super.getListCellRendererComponent(list, value, index, selected, focused);
            Friend friend = (Friend) value;
            ImageIcon icon = avatarIcon(friend.avatarPath, 28);
            setIcon(icon != null ? icon : letterAvatar(friend.nickname, 28));
            setIconTextGap(8);
            setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
            return this;
        }
    }

    private final class GroupRenderer extends DefaultListCellRenderer {
        @Override
        public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                      boolean selected, boolean focused) {
            super.getListCellRendererComponent(list, value, index, selected, focused);
            GroupItem group = (GroupItem) value;
            setIcon(letterAvatar(group.name, 28));
            setIconTextGap(8);
            setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
            return this;
        }
    }

    private record Friend(long id, String nickname, boolean online, String avatarPath, int unread) {
        @Override
        public String toString() {
            String base = (online ? "● " : "○ ") + nickname;
            return unread > 0 ? base + "  (" + unread + ")" : base;
        }
    }

    private record GroupItem(long id, String name, boolean anonymousEnabled, long ownerId, int unread) {
        @Override
        public String toString() {
            String base = (anonymousEnabled ? "匿名 · " : "群 · ") + name;
            return unread > 0 ? base + "  (" + unread + ")" : base;
        }
    }

    /** 圆角气泡，颜色与网页端保持一致。 */
    private static final class BubbleLabel extends JLabel {

        private final Color fill;

        private BubbleLabel(String text, Color fill, Color ink) {
            super(text);
            this.fill = fill;
            setForeground(ink);
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder(7, 11, 7, 11));
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(fill);
            g.fillRoundRect(0, 0, getWidth(), getHeight(), 14, 14);
            g.dispose();
            super.paintComponent(graphics);
        }
    }
}
