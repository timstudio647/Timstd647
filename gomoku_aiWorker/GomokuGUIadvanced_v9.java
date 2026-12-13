package Isolatedfunc;

import javax.swing.*;
import javax.swing.border.LineBorder;
import java.awt.*;
import java.awt.event.*;
import java.io.File;
import java.io.PrintWriter;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.List;

/*
 * ============================================================
 * Gomoku 五子棋 —— 整合版（类名保持：GomokuGUIadvanced_v3）
 * ============================================================
 *
 * 相比你之前的 v3 版本，本版的主要升级点：
 * 1) 右栏可滚动（JScrollPane）—— 小窗口时控件不再被裁掉。
 * 2) 右栏控件统一宽度/边框；下拉框与按钮完全对齐。
 * 3) 难度下拉移除“Beta”档，仅保留：简单/中等/困难。
 * 4) 新增独立按钮【Beta】：
 *    - 在 AI 思考时显示/隐藏“幽灵棋子”（搜索主线）叠加层；
 *    - 再次点击可随时关闭/打开，不影响真实对局。
 * 5) 计时到期提示强化：顶部条显示“时间结束，玩家判负”。
 * 6) PVE/PVP 模式一键切换；演示模式（AI vs AI）交替走子修复。
 * 7) 棋盘绘制自适应：始终在四周保留固定边距，视觉更稳定。
 *
 * 说明：
 * - AI 评分依旧以“白方”为最大化方（WHITE = Maximizer）。
 * - Demo/PVP 下黑方搜索时使用“最小化”选择策略（对齐白方视角评分）。
 * - 代码中以“======== AI 核心逻辑 ========”等标注了 AI 相关部分。
 */

public class GomokuGUIadvanced_v9 extends JFrame {

    // ======= 棋盘/常量 =======
    static final int SIZE = 15, CELL = 36, PADDING = 30, STONE = 16;
    static final int PANEL_W = PADDING * 2 + CELL * (SIZE - 1);
    static final int PANEL_H = PADDING * 2 + CELL * (SIZE - 1);
    static final int EMPTY = 0, BLACK = 1, WHITE = 2;

    // 右栏统一尺寸
    static final int SIDE_W = 180;
    static final Dimension SIDE_BTN = new Dimension(SIDE_W, 42);

    // ======= 难度/时间（已移除 Beta 档）=======
    // 0=Easy(defense, player ∞), 1=Normal(20s), 2=Hard(15s)
    private int difficulty = 1;
    private final int[] ATTACK_W   = {80, 100, 150};
    private final int[] DEFENSE_W  = {130, 100, 80};
    private final int[] DEPTH      = {2, 3, 3};
    private final int[] CAND_RANGE = {2, 2, 3};
    private final int[] PLAYER_TIME_SEC = {Integer.MAX_VALUE, 20, 15};
    private final int AI_TIME_SEC = 20;

    // ======= UI =======
    private BoardPanel boardPanel;
    private JLabel status, aiTimerLabel, playerTimerLabel;
    private JButton newBtn, undoBtn, saveBtn, loadBtn, switchBtn, demoBtn, historyBtn;
    private JButton modeBtn;              // PVE/PVP 切换
    private JButton betaBtn;              // 幽灵棋子开关
    private JComboBox<String> diffBox;

    // ======= 模式 =======
    private enum GameMode { PVE, PVP }
    private GameMode gameMode = GameMode.PVE;
    private boolean humanAsBlack = true;

    // ======= 对局状态 =======
    private final int[][] board = new int[SIZE][SIZE];
    private final List<Point> moves = new ArrayList<>();
    private boolean playerTurn = true;    // PVE：true=玩家回合
    private boolean gameOver = false;
    private int currentColor = BLACK;     // PVP 当前轮到的颜色

    // ======= 计时 =======
    private javax.swing.Timer playerTimer;
    private long playerDeadlineMillis;

    // ======= AI 时间预算 =======
    private volatile long aiDeadlineNanos;

    // ======= Demo（AI vs AI）=======
    private volatile boolean demoMode = false;
    private Thread demoThread;

    // ======= 历史 =======
    private final HistoryManager history = new HistoryManager();

    // ======= “幽灵棋子”叠加（Beta 按钮控制）=======
    private volatile boolean showBetaOverlay = false;               // 总开关
    private volatile boolean aiThinking = false;                    // AI 是否思考中
    private volatile List<Point> betaPath = Collections.synchronizedList(new ArrayList<>());
    private volatile long betaTouchNanos = 0L;                      // 叠加刷新节流（纳秒）

    public GomokuGUIadvanced_v9() {
        super("Gomoku — 五子棋 v9 (integrated)");

        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setLayout(new BorderLayout());

        // 棋盘
        boardPanel = new BoardPanel();
        boardPanel.setPreferredSize(new Dimension(PANEL_W, PANEL_H));
        add(boardPanel, BorderLayout.CENTER);

        // 顶部条：计时与 AI 用时
        JPanel timerBar = new JPanel(new FlowLayout(FlowLayout.CENTER, 24, 10));
        timerBar.setOpaque(true);
        timerBar.setBackground(new Color(255, 244, 210));
        timerBar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, new Color(220, 190, 120)));

        playerTimerLabel = new JLabel("玩家计时: ∞");
        playerTimerLabel.setFont(new Font("Microsoft YaHei", Font.BOLD, 16));
        playerTimerLabel.setForeground(new Color(30, 30, 30));

        aiTimerLabel = new JLabel("AI: 待机");
        aiTimerLabel.setFont(new Font("Microsoft YaHei", Font.BOLD, 16));
        aiTimerLabel.setForeground(new Color(30, 30, 30));

        timerBar.add(playerTimerLabel);
        timerBar.add(aiTimerLabel);
        add(timerBar, BorderLayout.NORTH);

        // 右栏（可滚动）
        JPanel rightPanel = new JPanel();
        rightPanel.setBackground(new Color(247, 206, 120));
        rightPanel.setBorder(BorderFactory.createEmptyBorder(20, 18, 20, 18));
        rightPanel.setLayout(new BoxLayout(rightPanel, BoxLayout.Y_AXIS));

        status = new JLabel("落子： 玩家(黑)");
        status.setFont(new Font("Microsoft YaHei", Font.BOLD, 18));
        status.setForeground(new Color(70, 45, 20));
        status.setAlignmentX(Component.CENTER_ALIGNMENT);
        rightPanel.add(status);
        rightPanel.add(Box.createVerticalStrut(18));

        JLabel modeTitle = new JLabel("对战模式");
        asTitleLabel(modeTitle, rightPanel);

        modeBtn = createControlButton("切换到  PVP");
        rightPanel.add(modeBtn);
        rightPanel.add(Box.createVerticalStrut(14));

        JLabel diffTitle = new JLabel("AI 难度(仅PVE)");
        asTitleLabel(diffTitle, rightPanel);

        diffBox = new JComboBox<>(new String[]{"简单(防守)", "中等(平衡)", "困难(进攻)"}); // 已移除 Beta
        diffBox.setSelectedIndex(difficulty);
        stylizeCombo(diffBox);
        rightPanel.add(diffBox);
        rightPanel.add(Box.createVerticalStrut(18));

        newBtn     = createControlButton("新对局");
        undoBtn    = createControlButton("悔棋");
        saveBtn    = createControlButton("存盘");
        loadBtn    = createControlButton("读盘");
        switchBtn  = createControlButton("切换先手");
        demoBtn    = createControlButton("演示模式");
        historyBtn = createControlButton("历史对局");
        betaBtn    = createControlButton("Beta");

        rightPanel.add(newBtn);      rightPanel.add(Box.createVerticalStrut(10));
        rightPanel.add(undoBtn);     rightPanel.add(Box.createVerticalStrut(10));
        rightPanel.add(saveBtn);     rightPanel.add(Box.createVerticalStrut(10));
        rightPanel.add(loadBtn);     rightPanel.add(Box.createVerticalStrut(10));
        rightPanel.add(switchBtn);   rightPanel.add(Box.createVerticalStrut(10));
        rightPanel.add(demoBtn);     rightPanel.add(Box.createVerticalStrut(10));
        rightPanel.add(historyBtn);  rightPanel.add(Box.createVerticalStrut(10));
        rightPanel.add(betaBtn);
        rightPanel.add(Box.createVerticalGlue());

        JScrollPane rightScroll = new JScrollPane(
                rightPanel,
                ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
        );
        rightScroll.setBorder(null);
        add(rightScroll, BorderLayout.EAST);

        // 事件
        newBtn.addActionListener(e -> { stopDemoIfRunning(); reset(); });
        undoBtn.addActionListener(e -> { if (!demoMode) undoOnePair(); });
        saveBtn.addActionListener(e -> saveGame());
        loadBtn.addActionListener(e -> { stopDemoIfRunning(); loadGame(); });
        switchBtn.addActionListener(e -> { stopDemoIfRunning(); toggleFirst(); });
        diffBox.addActionListener(e -> { difficulty = diffBox.getSelectedIndex(); updatePlayerTimerLabelForDifficulty(); });
        historyBtn.addActionListener(e -> new HistoryViewer(this, history).setVisible(true));
        demoBtn.addActionListener(e -> toggleDemoMode());
        modeBtn.addActionListener(e -> toggleMode());
        betaBtn.addActionListener(e -> {
            showBetaOverlay = !showBetaOverlay;
            if (!showBetaOverlay) betaPath.clear();
            betaBtn.setText(showBetaOverlay ? "Beta（开）" : "Beta");
            boardPanel.repaint();
        });

        // 玩家计时器
        playerTimer = new javax.swing.Timer(100, e -> onPlayerTick());

        pack();
        setLocationRelativeTo(null);
        applyModeSettings();
        reset();
    }

    // ---------- UI 小工具 ----------
    private void asTitleLabel(JLabel label, JPanel parent) {
        label.setFont(new Font("Microsoft YaHei", Font.BOLD, 14));
        label.setForeground(new Color(90, 60, 30));
        label.setAlignmentX(Component.CENTER_ALIGNMENT);
        label.setMaximumSize(SIDE_BTN);
        label.setPreferredSize(SIDE_BTN);
        label.setMinimumSize(SIDE_BTN);
        parent.add(label);
        parent.add(Box.createVerticalStrut(6));
    }
    private JButton createControlButton(String text) {
        JButton btn = new JButton(text);
        btn.setPreferredSize(SIDE_BTN);
        btn.setMinimumSize(SIDE_BTN);
        btn.setMaximumSize(SIDE_BTN);
        btn.setFont(new Font("Microsoft YaHei", Font.BOLD, 14));
        btn.setForeground(new Color(60, 40, 20));
        btn.setBackground(new Color(255, 232, 188));
        btn.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(new Color(170, 120, 60), 2, true),
                BorderFactory.createEmptyBorder(6, 10, 6, 10)
        ));
        btn.setFocusPainted(false);
        btn.setAlignmentX(Component.CENTER_ALIGNMENT);
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        btn.addMouseListener(new MouseAdapter() {
            @Override public void mouseEntered(MouseEvent e){ btn.setBackground(new Color(255,240,204)); }
            @Override public void mouseExited (MouseEvent e){ btn.setBackground(new Color(255,232,188)); }
            @Override public void mousePressed(MouseEvent e){ btn.setBackground(new Color(255,218,160)); }
            @Override public void mouseReleased(MouseEvent e){ btn.setBackground(new Color(255,240,204)); }
        });
        return btn;
    }
    private void stylizeCombo(JComboBox<String> combo) {
        combo.setMaximumSize(SIDE_BTN);
        combo.setPreferredSize(SIDE_BTN);
        combo.setMinimumSize(SIDE_BTN);
        combo.setFont(new Font("Microsoft YaHei", Font.PLAIN, 14));
        combo.setBackground(new Color(255, 239, 200));
        combo.setForeground(new Color(70, 45, 20));
        combo.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(new Color(170, 120, 60), 2, true),
                BorderFactory.createEmptyBorder(6, 10, 6, 10)
        ));
        combo.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        combo.setFocusable(false);
        combo.setAlignmentX(Component.CENTER_ALIGNMENT);
    }

    // ---------- 模式 & 控制 ----------
    private void applyModeSettings() {
        boolean isPve = (gameMode == GameMode.PVE);
        diffBox.setEnabled(isPve);
        demoBtn.setEnabled(isPve);
        if (!isPve) {
            if (demoMode) stopDemoIfRunning();
            demoMode = false;
            demoBtn.setText("演示模式");
            playerTimer.stop();
            playerTimerLabel.setText("PVP 模式");
            aiTimerLabel.setText("AI: 已禁用");
        } else {
            updatePlayerTimerLabelForDifficulty();
            aiTimerLabel.setText("AI: 待机");
        }
        modeBtn.setText(isPve ? "切换到  PVP" : "切换到  PVE");
        status.setText(isPve ? (humanAsBlack ? "落子： 玩家(黑)" : "AI 先手中...") :
                (currentColor == BLACK ? "轮到：黑方" : "轮到：白方"));
    }
    private void toggleMode() {
        stopDemoIfRunning();
        gameMode = (gameMode == GameMode.PVE) ? GameMode.PVP : GameMode.PVE;
        applyModeSettings();
        reset();
    }
    private void reset() {
        for (int i = 0; i < SIZE; i++) Arrays.fill(board[i], EMPTY);
        moves.clear();
        gameOver = false;
        betaPath.clear();

        if (gameMode == GameMode.PVE) {
            playerTurn = humanAsBlack;
            status.setText(playerTurn ? "落子： 玩家(黑)" : "AI 先手中...");
            if (playerTurn && !demoMode) startPlayerTimer();
            else if (!playerTurn && !demoMode) aiMove();
            else if (demoMode) startAIDemoLoop();
        } else {
            playerTimer.stop();
            currentColor = BLACK;
            status.setText("轮到：黑方");
        }
        boardPanel.repaint();
        history.startStopwatch();
    }
    private void toggleFirst() {
        humanAsBlack = !humanAsBlack;
        JOptionPane.showMessageDialog(this, humanAsBlack ? "玩家先手" : "电脑先手");
        stopDemoIfRunning();
        reset();
    }
    private void undoOnePair() {
        if (moves.isEmpty()) return;
        if (gameMode == GameMode.PVP) {
            Point last = moves.remove(moves.size()-1);
            board[last.x][last.y] = EMPTY;
            gameOver = false;
            currentColor = (currentColor == BLACK) ? WHITE : BLACK;
            status.setText(currentColor == BLACK ? "轮到：黑方" : "轮到：白方");
            boardPanel.repaint();
            return;
        }
        int count = Math.min(2, moves.size());
        while (count-- > 0) {
            Point p = moves.remove(moves.size()-1);
            board[p.x][p.y] = EMPTY;
        }
        gameOver = false;
        playerTurn = true;
        status.setText("落子： 玩家(黑)");
        boardPanel.repaint();
        startPlayerTimer();
    }
    private void saveGame() {
        try (PrintWriter pw = new PrintWriter("gomoku_save.txt")) {
            for (Point p : moves) pw.println(p.x + " " + p.y);
            JOptionPane.showMessageDialog(this, "棋局已保存");
        } catch (Exception e) {
            JOptionPane.showMessageDialog(this, "保存失败: " + e.getMessage());
        }
    }
    private void loadGame() {
        try (Scanner sc = new Scanner(new File("gomoku_save.txt"))) {
            for (int i = 0; i < SIZE; i++) Arrays.fill(board[i], EMPTY);
            moves.clear();
            boolean isBlack = true;
            while (sc.hasNextInt()) {
                int x = sc.nextInt(), y = sc.nextInt();
                board[x][y] = isBlack ? BLACK : WHITE;
                moves.add(new Point(x, y));
                isBlack = !isBlack;
            }
            gameOver = false;
            if (gameMode == GameMode.PVE) {
                playerTurn = true;
                status.setText("落子： 玩家(黑)");
                startPlayerTimer();
            } else {
                currentColor = (moves.size()%2==0) ? BLACK : WHITE;
                status.setText(currentColor == BLACK ? "轮到：黑方" : "轮到：白方");
            }
            boardPanel.repaint();
        } catch (Exception e) {
            JOptionPane.showMessageDialog(this, "读取失败: " + e.getMessage());
        }
    }

    // ---------- 计时 ----------
    private void updatePlayerTimerLabelForDifficulty() {
        if (gameMode != GameMode.PVE) return;
        if (PLAYER_TIME_SEC[difficulty] >= 1_000_000) {
            playerTimerLabel.setText("玩家计时: ∞");
            playerTimerLabel.setForeground(new Color(30, 30, 30));
        } else {
            playerTimerLabel.setText("玩家计时: " + PLAYER_TIME_SEC[difficulty] + "s");
            playerTimerLabel.setForeground(new Color(30, 30, 30));
        }
    }
    private void startPlayerTimer() {
        if (gameMode != GameMode.PVE) return;
        int secs = PLAYER_TIME_SEC[difficulty];
        if (secs >= 1_000_000) {
            playerTimer.stop();
            updatePlayerTimerLabelForDifficulty();
            return;
        }
        playerDeadlineMillis = System.currentTimeMillis() + secs * 1000L;
        playerTimer.start();
        onPlayerTick();
    }
    private void onPlayerTick() {
        if (gameMode != GameMode.PVE || !playerTurn || gameOver || demoMode) {
            playerTimer.stop();
            return;
        }
        long remain = playerDeadlineMillis - System.currentTimeMillis();
        if (remain <= 0) {
            playerTimer.stop();
            gameOver = true;
            status.setText("时间结束，玩家判负");
            history.finishAndStore(copyBoard(), "AI(白)", difficulty);
            boardPanel.repaint();
            return;
        }
        double s = remain / 1000.0;
        playerTimerLabel.setText(String.format("玩家计时: %.1fs", s));
        playerTimerLabel.setForeground(s <= 5.0 ? Color.RED : new Color(30, 30, 30));
    }

    // ---------- PVE：AI 下白 ----------
    private void aiMove() {
        new Thread(() -> {
            aiThinking = true;
            aiDeadlineNanos = System.nanoTime() + AI_TIME_SEC * 1_000_000_000L;
            aiTimerLabel.setText("AI: 思考中...");
            long start = System.currentTimeMillis();

            Point move = computeAIMoveSmart(); // 白
            if (move == null) move = new Point(SIZE/2, SIZE/2);
            board[move.x][move.y] = WHITE;
            moves.add(move);
            boolean win = checkWin(move.x, move.y, WHITE);
            long used = System.currentTimeMillis() - start;

            aiThinking = false;
            betaPath.clear();

            SwingUtilities.invokeLater(() -> {
                aiTimerLabel.setText(String.format("AI: %.2f 秒", used / 1000.0));
                if (win) {
                    gameOver = true;
                    status.setText("电脑胜利");
                    history.finishAndStore(copyBoard(), "AI(白)", difficulty);
                } else {
                    playerTurn = true;
                    status.setText("落子： 玩家(黑)");
                    if (!demoMode) startPlayerTimer();
                }
                boardPanel.repaint();
            });
        }, "AI-White").start();
    }

    // ---------- Demo：AI vs AI ----------
    private void toggleDemoMode() {
        if (gameMode != GameMode.PVE) {
            JOptionPane.showMessageDialog(this, "演示模式仅在人机对战模式下可用");
            return;
        }
        demoMode = !demoMode;
        if (demoMode) {
            playerTimer.stop();
            status.setText("AI 对战中...");
            startAIDemoLoop();
            demoBtn.setText("暂停演示");
        } else {
            status.setText("演示暂停（再次点击继续）");
            demoBtn.setText("演示模式");
            stopDemoIfRunning();
        }
    }
    private void startAIDemoLoop() {
        stopDemoIfRunning();
        demoThread = new Thread(() -> {
            boolean blackTurn = true;
            history.startStopwatch();
            while (demoMode && !gameOver) {
                if (blackTurn) {
                    aiThinking = true;
                    aiDeadlineNanos = System.nanoTime() + AI_TIME_SEC * 1_000_000_000L;
                    Point bm = computeAIMoveSmartForColor(BLACK); // 黑（最小化）
                    if (bm == null) bm = new Point(SIZE / 2, SIZE / 2);
                    board[bm.x][bm.y] = BLACK;
                    moves.add(bm);
                    aiThinking = false; betaPath.clear();
                    if (checkWin(bm.x, bm.y, BLACK)) {
                        gameOver = true;
                        SwingUtilities.invokeLater(() -> {
                            status.setText("演示结束：黑胜");
                            history.finishAndStore(copyBoard(), "黑(AI)", difficulty);
                            boardPanel.repaint();
                        });
                        break;
                    }
                    SwingUtilities.invokeLater(boardPanel::repaint);
                } else {
                    aiThinking = true;
                    aiDeadlineNanos = System.nanoTime() + AI_TIME_SEC * 1_000_000_000L;
                    Point wm = computeAIMoveSmart(); // 白（最大化）
                    if (wm == null) wm = new Point(SIZE / 2, SIZE / 2);
                    board[wm.x][wm.y] = WHITE;
                    moves.add(wm);
                    aiThinking = false; betaPath.clear();
                    if (checkWin(wm.x, wm.y, WHITE)) {
                        gameOver = true;
                        SwingUtilities.invokeLater(() -> {
                            status.setText("演示结束：白胜");
                            history.finishAndStore(copyBoard(), "白(AI)", difficulty);
                            boardPanel.repaint();
                        });
                        break;
                    }
                    SwingUtilities.invokeLater(boardPanel::repaint);
                }
                blackTurn = !blackTurn;
                sleepQuiet(300);
            }
        }, "AI-Demo");
        demoThread.start();
    }
    private void stopDemoIfRunning() {
        if (demoThread != null && demoThread.isAlive()) {
            demoMode = false;
            try { demoThread.join(200); } catch (InterruptedException ignored) {}
        }
        demoThread = null;
        demoBtn.setText("演示模式");
    }
    private static void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) {}
    }

    // ---------- 工具 & 胜负 ----------
    private boolean checkWin(int x, int y, int color) {
        int[][] d = {{1,0},{0,1},{1,1},{1,-1}};
        for (int[] v : d)
            if (1 + count(x,y,v[0],v[1],color) + count(x,y,-v[0],-v[1],color) >= 5) return true;
        return false;
    }
    private int count(int x,int y,int dx,int dy,int color){
        int c=0; for(int i=x+dx,j=y+dy; i>=0&&j>=0&&i<SIZE&&j<SIZE&&board[i][j]==color; i+=dx,j+=dy) c++; return c;
    }
    private boolean inBoard(int x,int y){ return x>=0&&y>=0&&x<SIZE&&y<SIZE; }
    private int[][] copyBoard() {
        int[][] snap = new int[SIZE][SIZE];
        for (int i = 0; i < SIZE; i++) snap[i] = Arrays.copyOf(board[i], SIZE);
        return snap;
    }

    // ---------- 棋盘面板 ----------
    private class BoardPanel extends JPanel {
        BoardPanel() {
            setBackground(new Color(238,197,120));
            addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) {
                    if (gameOver || demoMode) return;
                    Point p = posToCell(e.getX(), e.getY());
                    if (p == null || board[p.x][p.y] != EMPTY) return;

                    if (gameMode == GameMode.PVP) {
                        int color = currentColor;
                        board[p.x][p.y] = color;
                        moves.add(p);
                        if (checkWin(p.x,p.y,color)) {
                            gameOver = true;
                            status.setText(color == BLACK ? "黑方胜利" : "白方胜利");
                            history.finishAndStore(copyBoard(), color == BLACK ? "黑方(玩家)" : "白方(玩家)", difficulty);
                        } else {
                            currentColor = (color==BLACK)?WHITE:BLACK;
                            status.setText(currentColor == BLACK ? "轮到：黑方" : "轮到：白方");
                        }
                        repaint();
                        return;
                    }

                    if (!playerTurn) return;
                    board[p.x][p.y] = BLACK; moves.add(p);
                    if (checkWin(p.x,p.y,BLACK)) {
                        gameOver = true;
                        status.setText("玩家胜利");
                        history.finishAndStore(copyBoard(), "玩家(黑)", difficulty);
                        repaint();
                        playerTimer.stop();
                        return;
                    }
                    playerTurn = false;
                    playerTimer.stop();
                    status.setText("AI 思考中...");
                    aiMove();
                }
            });
        }
        @Override protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g;
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

            // 自适应网格尺寸：四周留 PADDING
            int w = getWidth(), h = getHeight();
            int usableW = Math.max(1, w - PADDING*2);
            int usableH = Math.max(1, h - PADDING*2);
            int cell = Math.min(usableW/(SIZE-1), usableH/(SIZE-1));
            int gridW = cell * (SIZE - 1);
            int gridH = cell * (SIZE - 1);
            int ox = (w - gridW) / 2;
            int oy = (h - gridH) / 2;

            g2.setColor(Color.DARK_GRAY);
            for (int i = 0; i < SIZE; i++) {
                int x = ox + i * cell;
                g2.drawLine(ox, oy + i * cell, ox + gridW, oy + i * cell);
                g2.drawLine(x, oy, x, oy + gridH);
            }
            int[] stars = {3,7,11};
            for (int sx: stars) for (int sy: stars)
                g2.fillOval(ox + sx*cell - 3, oy + sy*cell - 3, 6, 6);

            // 棋子
            for (int i = 0; i < SIZE; i++)
                for (int j = 0; j < SIZE; j++) {
                    if (board[i][j] == EMPTY) continue;
                    int cx = ox + i * cell, cy = oy + j * cell;
                    if (board[i][j] == BLACK) {
                        g2.setColor(Color.BLACK);
                        g2.fillOval(cx - STONE, cy - STONE, STONE*2, STONE*2);
                    } else {
                        g2.setColor(Color.WHITE);
                        g2.fillOval(cx - STONE, cy - STONE, STONE*2, STONE*2);
                        g2.setColor(Color.BLACK);
                        g2.drawOval(cx - STONE, cy - STONE, STONE*2, STONE*2);
                    }
                }

            // 最新落子高亮
            if (!moves.isEmpty()) {
                Point last = moves.get(moves.size()-1);
                int cx = ox + last.x * cell, cy = oy + last.y * cell;
                g2.setColor(new Color(220, 60, 60));
                g2.setStroke(new BasicStroke(2f));
                g2.drawRect(cx - STONE - 2, cy - STONE - 2, STONE*2 + 4, STONE*2 + 4);
            }

            // “幽灵棋子”叠加（Beta）
            if (showBetaOverlay && aiThinking && !betaPath.isEmpty()) {
                Graphics2D g3 = (Graphics2D) g2.create();
                g3.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                AlphaComposite ac = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.35f);
                g3.setComposite(ac);
                int idx = 0;
                for (Point p : new ArrayList<>(betaPath)) {
                    if (!inBoard(p.x, p.y)) continue;
                    int cx = ox + p.x * cell, cy = oy + p.y * cell;
                    int r = Math.max(6, Math.min(20, cell/2 - 2));
                    boolean isMaxSide = (idx % 2 == 0); // 白=最大化方
                    if (isMaxSide) { // 白
                        g3.setColor(Color.WHITE);
                        g3.fillOval(cx - r, cy - r, r*2, r*2);
                        g3.setColor(Color.BLACK); g3.drawOval(cx - r, cy - r, r*2, r*2);
                    } else {        // 黑
                        g3.setColor(Color.BLACK);
                        g3.fillOval(cx - r, cy - r, r*2, r*2);
                    }
                    g3.setComposite(AlphaComposite.SrcOver);
                    g3.setFont(getFont().deriveFont(Font.BOLD, Math.max(10, r)));
                    g3.setColor(new Color(200,40,40));
                    String s = String.valueOf(idx+1);
                    FontMetrics fm = g3.getFontMetrics();
                    g3.drawString(s, cx - fm.stringWidth(s)/2, cy + fm.getAscent()/2 - 2);
                    g3.setComposite(ac);
                    idx++;
                }
                g3.dispose();
            }
        }
        private Point posToCell(int mx, int my) {
            int w = getWidth(), h = getHeight();
            int usableW = Math.max(1, w - PADDING*2);
            int usableH = Math.max(1, h - PADDING*2);
            int cell = Math.min(usableW/(SIZE-1), usableH/(SIZE-1));
            int gridW = cell * (SIZE - 1);
            int gridH = cell * (SIZE - 1);
            int ox = (w - gridW) / 2;
            int oy = (h - gridH) / 2;

            int xi = Math.round((mx - ox) / (float) cell);
            int yi = Math.round((my - oy) / (float) cell);
            if (xi < 0 || yi < 0 || xi >= SIZE || yi >= SIZE) return null;
            int cx = ox + xi*cell, cy = oy + yi*cell;
            if (Math.max(Math.abs(mx - cx), Math.abs(my - cy)) <= cell/2) return new Point(xi, yi);
            return null;
        }
    }

    // =========================================================
    // ====================  历史记录  ==========================
    // =========================================================
    private static class HistoryEntry {
        final int[][] snapshot;
        final String winner;
        final int difficulty;
        final long durationMillis;
        HistoryEntry(int[][] snap, String winner, int diff, long dur) {
            this.snapshot = snap; this.winner = winner; this.difficulty = diff; this.durationMillis = dur;
        }
    }
    private static class HistoryManager {
        private final List<HistoryEntry> entries = new ArrayList<>();
        private Instant start;
        void startStopwatch() { start = Instant.now(); }
        void finishAndStore(int[][] snap, String winner, int diff) {
            long dur = start == null ? 0L : Duration.between(start, Instant.now()).toMillis();
            entries.add(new HistoryEntry(snap, winner, diff, dur));
        }
        List<HistoryEntry> all() { return entries; }
        long countPlayerWins() {
            return entries.stream().filter(e -> e.winner.contains("玩家")).count();
        }
        long countAIWins() {
            return entries.stream().filter(e -> e.winner.contains("AI") || e.winner.contains("电脑")).count();
        }
    }
    private static class HistoryViewer extends JDialog {
        HistoryViewer(JFrame owner, HistoryManager history) {
            super(owner, "历史对局", true);
            setLayout(new BorderLayout());

            long pw = history.countPlayerWins();
            long aw = history.countAIWins();
            long total = Math.max(1, history.all().size());
            double pRate = pw*100.0/total, aRate = aw*100.0/total;
            JLabel stats = new JLabel(String.format("总局数: %d    玩家胜: %d (%.1f%%)    AI胜: %d (%.1f%%)",
                    history.all().size(), pw, pRate, aw, aRate));
            stats.setBorder(BorderFactory.createEmptyBorder(8,8,8,8));
            add(stats, BorderLayout.NORTH);

            List<HistoryEntry> all = history.all();
            if (all.isEmpty()) {
                JLabel empty = new JLabel("暂无对局记录", SwingConstants.CENTER);
                empty.setBorder(BorderFactory.createEmptyBorder(16,16,16,16));
                add(empty, BorderLayout.CENTER);
            } else {
                JPanel listPanel = new JPanel(new GridLayout(0, 2, 8, 8));
                int start = Math.max(0, all.size()-10);
                for (int i = all.size()-1; i >= start; i--) {
                    HistoryEntry e = all.get(i);
                    JPanel row = new JPanel(new BorderLayout());
                    row.setBorder(BorderFactory.createCompoundBorder(
                            BorderFactory.createLineBorder(Color.LIGHT_GRAY),
                            BorderFactory.createEmptyBorder(6,6,6,6)));

                    JLabel meta = new JLabel(String.format(
                            "<html>胜者: %s<br/>难度: %s<br/>用时: %.1fs</html>",
                            e.winner, diffName(e.difficulty), e.durationMillis/1000.0));
                    row.add(meta, BorderLayout.WEST);
                    BoardSnapshotPanel snapPanel = new BoardSnapshotPanel(e.snapshot);
                    row.add(snapPanel, BorderLayout.CENTER);
                    listPanel.add(row);
                }
                add(new JScrollPane(listPanel), BorderLayout.CENTER);
            }

            JButton close = new JButton("关闭");
            close.addActionListener(ev -> dispose());
            JPanel south = new JPanel(new FlowLayout(FlowLayout.RIGHT));
            south.add(close);
            add(south, BorderLayout.SOUTH);

            setSize(800, 600);
            setLocationRelativeTo(owner);
        }
        private static String diffName(int d){
            return d==0?"简单(防守)": d==1?"中等(平衡)":"困难(进攻)";
        }
        private static class BoardSnapshotPanel extends JPanel {
            final int[][] snap;
            BoardSnapshotPanel(int[][] snap) {
                this.snap = snap;
                setPreferredSize(new Dimension(240, 240));
            }
            @Override protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                Graphics2D g2=(Graphics2D)g;
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int N = snap.length;
                int pad = 8;
                int cell = Math.min((getWidth()-pad*2)/(N-1), (getHeight()-pad*2)/(N-1));
                int radius = Math.max(3, cell/3);
                g2.setColor(new Color(238,197,120));
                g2.fillRect(0,0,getWidth(),getHeight());
                g2.setColor(Color.DARK_GRAY);
                for (int i=0;i<N;i++){
                    int x = pad + i*cell;
                    g2.drawLine(pad, pad + i*cell, pad + cell*(N-1), pad + i*cell);
                    g2.drawLine(x, pad, x, pad + cell*(N-1));
                }
                for (int i=0;i<N;i++) for (int j=0;j<N;j++) if (snap[i][j]!=0){
                    int cx = pad + i*cell, cy = pad + j*cell;
                    if (snap[i][j]==1) { g2.setColor(Color.BLACK); g2.fillOval(cx-radius, cy-radius, radius*2, radius*2); }
                    else { g2.setColor(Color.WHITE); g2.fillOval(cx-radius, cy-radius, radius*2, radius*2); g2.setColor(Color.BLACK); g2.drawOval(cx-radius, cy-radius, radius*2, radius*2); }
                }
            }
        }
    }

    // =========================================================
    // ==================  AI 核心逻辑开始  =====================
    // =========================================================

    private static class SearchResult {
        Point move; int score;
        SearchResult(Point m, int s){ move=m; score=s; }
    }

    // —— 幽灵棋子路径：由搜索在合适时机回调，界面节流刷新
    private void betaOverlaySetPath(Deque<Point> path) {
        if (!showBetaOverlay || !aiThinking) return;
        long now = System.nanoTime();
        if (now - betaTouchNanos < 30_000_000L) return; // 30ms 节流
        betaTouchNanos = now;
        betaPath = new ArrayList<>(path);
        SwingUtilities.invokeLater(boardPanel::repaint);
    }

    // —— 白方智能：以白方（最大化）视角评估
    private Point computeAIMoveSmart() {
        Point win = findWinningMove(WHITE); if (win != null) return win;
        Point block = findWinningMove(BLACK); if (block != null) return block;
        Point pattern = findAggressivePatternMove(WHITE); if (pattern != null) return pattern;

        int alpha = Integer.MIN_VALUE/4, beta = Integer.MAX_VALUE/4;
        Point best = null; int bestScore = Integer.MIN_VALUE/4;

        for (int d = 1; d <= DEPTH[difficulty]; d++) {
            if (System.nanoTime() >= aiDeadlineNanos) break;
            Deque<Point> path = new ArrayDeque<>();
            SearchResult r = searchRootWHITE(d, best, alpha, beta, path);
            if (r == null) break;
            if (r.score <= alpha || r.score >= beta) { // 窗口失败重搜
                r = searchRootWHITE(d, best, Integer.MIN_VALUE/4, Integer.MAX_VALUE/4, path);
                if (r == null) break;
            }
            best = r.move; bestScore = r.score;
            if (bestScore >= 900_000) break; // 近必胜
        }
        return best != null ? best : genFallback();
    }

    // —— 任意颜色：黑方以“最小化”策略选择（评分依旧对白有利）
    private Point computeAIMoveSmartForColor(int color) {
        int foe = (color == BLACK ? WHITE : BLACK);
        Point win = findWinningMove(color); if (win != null) return win;
        Point block = findWinningMove(foe); if (block != null) return block;
        Point pattern = findAggressivePatternMove(color); if (pattern != null) return pattern;

        int alpha = Integer.MIN_VALUE/4, beta = Integer.MAX_VALUE/4;
        Point best = null; int bestScore = (color==WHITE) ? Integer.MIN_VALUE/4 : Integer.MAX_VALUE/4;

        for (int d = 1; d <= DEPTH[difficulty]; d++) {
            if (System.nanoTime() >= aiDeadlineNanos) break;
            Deque<Point> path = new ArrayDeque<>();
            SearchResult r = searchRootCOLOR(d, color, best, alpha, beta, path);
            if (r == null) break;
            if (r.score <= alpha || r.score >= beta) {
                r = searchRootCOLOR(d, color, best, Integer.MIN_VALUE/4, Integer.MAX_VALUE/4, path);
                if (r == null) break;
            }
            best = r.move; bestScore = r.score;
            if ((color==WHITE && bestScore >= 900_000) ||
                (color==BLACK && bestScore <= -900_000)) break;
        }
        return best != null ? best : genFallback();
    }

    // —— 根搜索：白方（最大化）
    private SearchResult searchRootWHITE(int depth, Point pvMove, int alpha, int beta, Deque<Point> path) {
        List<Point> cand = genCandidates();
        if (pvMove != null && cand.remove(pvMove)) cand.add(0, pvMove); // PV 置顶
        Point best = null; int bestScore = Integer.MIN_VALUE/4;

        for (Point p : cand) {
            if (System.nanoTime() >= aiDeadlineNanos) break;

            path.addLast(p); betaOverlaySetPath(path);

            board[p.x][p.y] = WHITE;
            int sc = checkWin(p.x,p.y,WHITE) ? Integer.MAX_VALUE/16
                    : alphabeta(depth-1, alpha, beta, false, 1, path); // 下一手黑
            board[p.x][p.y] = EMPTY;

            path.removeLast();

            if (sc > bestScore) { bestScore = sc; best = p; }
            if (bestScore > alpha) alpha = bestScore;
            if (alpha >= beta) break;
        }
        return best == null ? null : new SearchResult(best, bestScore);
    }

    // —— 根搜索：任意颜色（白=最大化，黑=最小化）
    private SearchResult searchRootCOLOR(int depth, int color, Point pvMove, int alpha, int beta, Deque<Point> path) {
        List<Point> cand = genCandidates();
        if (pvMove != null && cand.remove(pvMove)) cand.add(0, pvMove);

        Point best = null;
        int bestScore = (color==WHITE) ? Integer.MIN_VALUE/4 : Integer.MAX_VALUE/4;

        for (Point p : cand) {
            if (System.nanoTime() >= aiDeadlineNanos) break;

            path.addLast(p); betaOverlaySetPath(path);

            board[p.x][p.y] = color;
            boolean nextIsWhite = (color == BLACK);          // 当前下完，下一手是否白
            int sc = checkWin(p.x,p.y,color)
                    ? (color==WHITE ? Integer.MAX_VALUE/16 : Integer.MIN_VALUE/16)
                    : alphabeta(depth-1, alpha, beta, nextIsWhite, 1, path);
            board[p.x][p.y] = EMPTY;

            path.removeLast();

            if (color == WHITE) {
                if (sc > bestScore) { bestScore = sc; best = p; }
                if (bestScore > alpha) alpha = bestScore;
            } else { // BLACK：最小化
                if (sc < bestScore) { bestScore = sc; best = p; }
                if (bestScore < beta) beta = bestScore;
            }
            if (alpha >= beta) break;
        }
        return best == null ? null : new SearchResult(best, bestScore);
    }

    // —— AlphaBeta（maxTurn=true 表示“白方走”）
    private int alphabeta(int depth, int alpha, int beta, boolean maxTurn, int ply, Deque<Point> path) {
        if (System.nanoTime() >= aiDeadlineNanos || depth == 0) return evaluateDynamic();
        List<Point> cand = genCandidates();
        if (cand.isEmpty()) return evaluateDynamic();

        if (maxTurn) { // 白（最大化）
            int val = Integer.MIN_VALUE/4;
            for (Point p : cand) {
                if (System.nanoTime() >= aiDeadlineNanos) break;

                path.addLast(p); betaOverlaySetPath(path);

                board[p.x][p.y] = WHITE;
                int sc = checkWin(p.x,p.y,WHITE) ? Integer.MAX_VALUE/16
                        : alphabeta(depth-1, alpha, beta, false, ply+1, path);
                board[p.x][p.y] = EMPTY;

                path.removeLast();

                if (sc > val) val = sc;
                if (val > alpha) alpha = val;
                if (alpha >= beta) break;
            }
            return val;
        } else {       // 黑（最小化）
            int val = Integer.MAX_VALUE/4;
            for (Point p : cand) {
                if (System.nanoTime() >= aiDeadlineNanos) break;

                path.addLast(p); betaOverlaySetPath(path);

                board[p.x][p.y] = BLACK;
                int sc = checkWin(p.x,p.y,BLACK) ? Integer.MIN_VALUE/16
                        : alphabeta(depth-1, alpha, beta, true, ply+1, path);
                board[p.x][p.y] = EMPTY;

                path.removeLast();

                if (sc < val) val = sc;
                if (val < beta) beta = val;
                if (alpha >= beta) break;
            }
            return val;
        }
    }

    // —— 动态评估（白的进攻 - 黑的防守）
    private int evaluateDynamic() {
        int totalStones = moves.size();
        double phase = totalStones < 20 ? 0.5 : totalStones < 60 ? 1.0 : 1.5;
        int atk = evaluateFor(WHITE, true);
        int def = evaluateFor(BLACK, false);
        return (int)(atk * ATTACK_W[difficulty] * phase - def * DEFENSE_W[difficulty]);
    }
    private int evaluateFor(int color, boolean offensive) {
        int score=0; int[][] dirs={{1,0},{0,1},{1,1},{1,-1}};
        for (int x=0;x<SIZE;x++) for (int y=0;y<SIZE;y++) if (board[x][y]==color)
            for (int[] d: dirs) score += scoreLine(x,y,d[0],d[1],color,offensive);
        return score;
    }
    private int scoreLine(int x,int y,int dx,int dy,int color, boolean offensive){
        if (inBoard(x-dx,y-dy) && board[x-dx][y-dy]==color) return 0; // 段首
        int cnt=1; int i=x+dx,j=y+dy; while(inBoard(i,j)&&board[i][j]==color){cnt++; i+=dx; j+=dy;}
        boolean o1 = inBoard(i,j) && board[i][j]==EMPTY;
        int i2=x-dx,j2=y-dy; while(inBoard(i2,j2)&&board[i2][j2]==color){cnt++; i2-=dx; j2-=dy;}
        boolean o2 = inBoard(i2,j2) && board[i2][j2]==EMPTY;
        int open=(o1?1:0)+(o2?1:0);

        if (cnt>=5) return 1_000_000;
        if (cnt==4) return open==2 ? 150_000 : 18_000;
        if (cnt==3) return open==2 ? (offensive? 14_000 : 7_000) : 900;
        if (cnt==2) return open==2 ? (offensive? 700 : 400) : 80;
        if (cnt==1 && open==2) return offensive? 20 : 10;
        return 0;
    }

    // —— 即杀/挡杀/造势（轻量战术）
    private Point findWinningMove(int color) {
        for (int i=0;i<SIZE;i++) for (int j=0;j<SIZE;j++) if (board[i][j]==EMPTY) {
            board[i][j]=color;
            boolean win = checkWin(i,j,color);
            board[i][j]=EMPTY;
            if (win) return new Point(i,j);
        }
        return null;
    }
    private Point findAggressivePatternMove(int color) {
        List<Point> bestMoves = new ArrayList<>();
        int bestVal = 0;
        for (int x=0;x<SIZE;x++) for (int y=0;y<SIZE;y++) if (board[x][y]==EMPTY) {
            int val = countPatternPotential(x,y,color);
            if (val > bestVal) { bestVal = val; bestMoves.clear(); bestMoves.add(new Point(x,y)); }
            else if (val == bestVal && val>0) bestMoves.add(new Point(x,y));
        }
        if (bestVal > 3 && !bestMoves.isEmpty())
            return bestMoves.get(new Random().nextInt(bestMoves.size()));
        return null;
    }
    private int countPatternPotential(int x,int y,int color){
        int score=0; int[][] dirs={{1,0},{0,1},{1,1},{1,-1}};
        for(int[] d:dirs){
            int c=1+countDir(x,y,d[0],d[1],color)+countDir(x,y,-d[0],-d[1],color);
            boolean o1=openEnd(x,y,d[0],d[1]);
            boolean o2=openEnd(x,y,-d[0],-d[1]);
            if(c==3 && o1 && o2) score+=2;        // 活三潜力
            if(c==4 && (o1||o2)) score+=4;        // 冲四潜力
        }
        return score;
    }
    private int countDir(int x,int y,int dx,int dy,int color){
        int c=0; int i=x+dx,j=y+dy;
        while(inBoard(i,j)&&board[i][j]==color){c++; i+=dx;j+=dy;}
        return c;
    }
    private boolean openEnd(int x,int y,int dx,int dy){
        int i=x+dx,j=y+dy;
        while(inBoard(i,j) && board[i][j]!=EMPTY){ i+=dx; j+=dy; }
        return inBoard(i,j);
    }

    // —— 候选生成（邻域聚焦 + 中心偏好）
    private List<Point> genCandidates() {
        List<Point> out = new ArrayList<>();
        boolean[][] mark = new boolean[SIZE][SIZE];
        int R = CAND_RANGE[difficulty]; boolean has=false;

        for (int i=0;i<SIZE;i++) for (int j=0;j<SIZE;j++) if (board[i][j]!=EMPTY){
            has=true;
            for (int dx=-R; dx<=R; dx++) for (int dy=-R; dy<=R; dy++){
                int x=i+dx,y=j+dy;
                if (inBoard(x,y) && board[x][y]==EMPTY && !mark[x][y]){
                    mark[x][y]=true; out.add(new Point(x,y));
                }
            }
        }
        if (!has) out.add(new Point(SIZE/2, SIZE/2));

        out.sort(Comparator.comparingInt(p -> (Math.abs(p.x-SIZE/2)+Math.abs(p.y-SIZE/2))));
        return out;
    }
    private Point genFallback() {
        List<Point> cand = genCandidates();
        return cand.isEmpty() ? new Point(SIZE/2, SIZE/2) : cand.get(new Random().nextInt(cand.size()));
    }

    // ==================  AI 核心逻辑结束  =====================
    // =========================================================

    // ---------- 入口 ----------
    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new GomokuGUIadvanced_v9().setVisible(true));
    }
}
