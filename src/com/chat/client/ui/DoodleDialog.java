package com.chat.client.ui;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JToggleButton;

/**
 * 手绘板：画笔、橡皮、颜色、粗细、撤销、清空，导出 PNG 后按图片消息发送。
 */
public final class DoodleDialog extends JDialog {

    private static final int CANVAS_WIDTH = 560;
    private static final int CANVAS_HEIGHT = 380;
    private static final int MAX_HISTORY = 12;
    private static final Color[] COLORS = {
            Color.BLACK, new Color(0xE53935), new Color(0xFB8C00),
            new Color(0x43A047), new Color(0x1E88E5), new Color(0x8E24AA)};

    private final BufferedImage canvas = new BufferedImage(
            CANVAS_WIDTH, CANVAS_HEIGHT, BufferedImage.TYPE_INT_RGB);
    private final Deque<BufferedImage> history = new ArrayDeque<>();
    private final Consumer<byte[]> onSend;
    private final JPanel board = new JPanel() {
        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            g.drawImage(canvas, 0, 0, null);
        }
    };

    private Color color = Color.BLACK;
    private float strokeWidth = 4f;
    private boolean eraser;
    private Point lastPoint;

    public DoodleDialog(JFrame owner, Consumer<byte[]> onSend) {
        super(owner, "手绘", true);
        this.onSend = onSend;
        fillWhite();
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setLayout(new BorderLayout(0, 8));

        add(buildTools(), BorderLayout.NORTH);
        board.setPreferredSize(new Dimension(CANVAS_WIDTH, CANVAS_HEIGHT));
        board.setBackground(Color.WHITE);
        board.setBorder(BorderFactory.createLineBorder(new Color(0xE0E0E0)));
        board.setCursor(Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR));
        board.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                pushHistory();
                lastPoint = e.getPoint();
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                lastPoint = null;
            }
        });
        board.addMouseMotionListener(new MouseAdapter() {
            @Override
            public void mouseDragged(MouseEvent e) {
                if (lastPoint == null) {
                    return;
                }
                drawLine(lastPoint, e.getPoint());
                lastPoint = e.getPoint();
            }
        });
        add(board, BorderLayout.CENTER);
        add(buildFooter(), BorderLayout.SOUTH);

        pack();
        setResizable(false);
        setLocationRelativeTo(owner);
    }

    private JPanel buildTools() {
        JPanel tools = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        tools.setBorder(BorderFactory.createEmptyBorder(10, 12, 0, 12));

        ButtonGroup colors = new ButtonGroup();
        for (Color value : COLORS) {
            JToggleButton swatch = new JToggleButton();
            swatch.setPreferredSize(new Dimension(22, 22));
            swatch.setBackground(value);
            swatch.setOpaque(true);
            swatch.setFocusPainted(false);
            swatch.setToolTipText("颜色");
            swatch.addActionListener(e -> {
                color = value;
                eraser = false;
            });
            colors.add(swatch);
            tools.add(swatch);
            if (value == color) {
                swatch.setSelected(true);
            }
        }

        tools.add(Box.createHorizontalStrut(8));

        ButtonGroup widths = new ButtonGroup();
        String[] labels = {"细", "中", "粗"};
        float[] values = {2f, 5f, 10f};
        for (int i = 0; i < labels.length; i++) {
            float width = values[i];
            JToggleButton button = new JToggleButton(labels[i]);
            button.setFocusPainted(false);
            button.addActionListener(e -> strokeWidth = width);
            widths.add(button);
            tools.add(button);
            if (i == 1) {
                button.setSelected(true);
            }
        }

        tools.add(Box.createHorizontalStrut(8));

        JToggleButton eraserButton = new JToggleButton("橡皮");
        eraserButton.setFocusPainted(false);
        eraserButton.addActionListener(e -> eraser = eraserButton.isSelected());
        tools.add(eraserButton);

        JButton undo = new JButton("撤销");
        undo.addActionListener(e -> undo());
        tools.add(undo);

        JButton clear = new JButton("清空");
        clear.addActionListener(e -> {
            pushHistory();
            fillWhite();
            board.repaint();
        });
        tools.add(clear);

        JLabel hint = new JLabel("按住拖动即可绘制");
        hint.setForeground(new Color(0x999999));
        tools.add(hint);
        return tools;
    }

    private JPanel buildFooter() {
        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        footer.setBorder(BorderFactory.createEmptyBorder(0, 12, 12, 12));
        JButton cancel = new JButton("取消");
        cancel.addActionListener(e -> dispose());
        JButton send = new JButton("发送");
        send.addActionListener(e -> sendImage());
        footer.add(cancel);
        footer.add(send);
        return footer;
    }

    private void drawLine(Point from, Point to) {
        Graphics2D g = canvas.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(eraser ? Color.WHITE : color);
        g.setStroke(new BasicStroke(eraser ? strokeWidth * 2 : strokeWidth,
                BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.drawLine(from.x, from.y, to.x, to.y);
        g.dispose();
        board.repaint();
    }

    private void pushHistory() {
        if (history.size() >= MAX_HISTORY) {
            history.removeLast();
        }
        history.push(copy(canvas));
    }

    private void undo() {
        if (history.isEmpty()) {
            return;
        }
        BufferedImage previous = history.pop();
        Graphics2D g = canvas.createGraphics();
        g.drawImage(previous, 0, 0, null);
        g.dispose();
        board.repaint();
    }

    private void fillWhite() {
        Graphics2D g = canvas.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, CANVAS_WIDTH, CANVAS_HEIGHT);
        g.dispose();
    }

    private void sendImage() {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(canvas, "png", out);
            byte[] bytes = out.toByteArray();
            dispose();
            onSend.accept(bytes);
        } catch (Exception e) {
            JOptionPane.showMessageDialog(this, "导出图片失败：" + e.getMessage(),
                    "手绘", JOptionPane.ERROR_MESSAGE);
        }
    }

    private static BufferedImage copy(BufferedImage source) {
        BufferedImage image = new BufferedImage(
                source.getWidth(), source.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.drawImage(source, 0, 0, null);
        g.dispose();
        return image;
    }
}
