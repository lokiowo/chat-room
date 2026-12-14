package com.chat.client;

import com.chat.client.ui.LoginFrame;
import com.formdev.flatlaf.FlatDarkLaf;
import javax.swing.SwingUtilities;

/**
 * 桌面客户端入口。
 */
public final class ClientMain {

    public static void main(String[] args) {
        FlatDarkLaf.setup();
        SwingUtilities.invokeLater(() -> new LoginFrame().setVisible(true));
    }
}
