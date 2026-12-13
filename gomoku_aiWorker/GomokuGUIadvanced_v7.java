package Isolatedfunc;

import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.io.File;
import java.io.PrintWriter;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.List;
import java.util.Scanner;

public class GomokuGUIadvanced_v7 extends JFrame {

    // ---- 基础常量（绘制时会按视口自适应，无需改动） ----
    static final int SIZE = 15;
    static final int PADDING = 24;       // 内边距
    static final int BASE_CELL = 48;     // 用于首选大小，让滚动条更友好
    static final int EMPTY = 0, BLACK = 1, WHITE = 2;

    // ---- 难度与限时（仅 PVE 生效） ----
    private int difficulty = 1; // 0 简单、1 中等、2 困难
    private final int[] ATTACK_W   = {80, 100, 150};
    private final int[] DEFENSE_W  = {130, 100, 80};
    private final int[] DEPTH      = {2, 3, 3};
    private final int[] CAND_RANGE = {2, 2, 3};
    private final int[] PLAYER_TIME_SEC = {Integer.MAX_VALUE, 20, 15};
    private final int AI_TIME_SEC = 20;

    // ---- 模式与先手 ----
    private enum GameMode { PVE, PVP }
    private GameMode gameMode = GameMode.PVE;
    private boolean playerStarts = true;     // PVE: 玩家是否先手(黑)；PVP: 黑是否先手
    private int currentColor = BLACK;        // PVP 使用

    // ---- UI ----
    private BoardPanel boardPanel;
    private JScrollPane boardScroll;
    private JLabel status, aiTimerLabel, playerTimerLabel, messageLabel;
    private JButton newBtn, undoBtn, saveBtn, loadBtn, switchBtn, demoBtn, historyBtn, modeBtn;
    private JComboBox<String> diffBox;

    // ---- 棋局状态 ----
    private final int[][] board = new int[SIZE][SIZE];
    private final java.util.List<Point> moves = new ArrayList<>();
    private boolean playerTurn = true;   // PVE：是否轮到玩家（黑）
    private boolean gameOver = false;

    // ---- 计时器（玩家，仅 PVE） ----
    private javax.swing.Timer playerTimer;
    private long playerDeadlineMillis;

    // ---- AI 时间预算（纳秒） ----
    private volatile long aiDeadlineNanos;

    // ---- 演示模式（AI vs AI，仅 PVE） ----
    private volatile boolean demoMode = false;
    private Thread demoThread;

    // ---- 历史记录 ----
    private final HistoryManager history = new HistoryManager();

    // ---- Threat Memory ----
    private final double[][] threatHeatHumanVsAI = new double[SIZE][SIZE];
    private final double[][] threatHeatAI_Black  = new double[SIZE][SIZE];
    private final double[][] threatHeatAI_White  = new double[SIZE][SIZE];
    private static final double THREAT_DECAY = 0.90;
    private static final double THREAT_BOOST = 1.00;
    private static final int    THREAT_PENALTY_UNIT = 100;
    private int searchMaxColor = WHITE;
    private double[][] evalThreatHeat = null;

    // ---- 渲染冻结（搜索时只画快照，杜绝幽灵棋子） ----
    private volatile boolean freezePaint = false;
    private int[][] paintSnapshot = null;

    public GomokuGUIadvanced_v7() {
        super("Gomoku – 五子棋 v7");
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setLayout(new BorderLayout());

        // 棋盘（可滚动）
        boardPanel = new BoardPanel();
        boardScroll = new JScrollPane(boardPanel);
        boardScroll.setBorder(null);
        boardScroll.getVerticalScrollBar().setUnitIncrement(36);
        add(boardScroll, BorderLayout.CENTER);

        // 顶部：提示与计时
        messageLabel = new JLabel("");
        messageLabel.setFont(new Font("Microsoft YaHei", Font.BOLD, 16));
        messageLabel.setForeground(new Color(160, 40, 40));

        playerTimerLabel = new JLabel("玩家计时: ∞");
        playerTimerLabel.setFont(new Font("Microsoft YaHei", Font.BOLD, 16));
        playerTimerLabel.setForeground(new Color(30, 30, 30));

        aiTimerLabel = new JLabel("AI: 待机");
        aiTimerLabel.setFont(new Font("Microsoft YaHei", Font.BOLD, 16));
        aiTimerLabel.setForeground(new Color(30, 30, 30));

        JPanel timerBar = new JPanel(new FlowLayout(FlowLayout.CENTER, 24, 10));
        timerBar.setBackground(new Color(255, 244, 210));
        timerBar.setBorder(BorderFactory.createMatteBorder(0,0,1,0,new Color(220,190,120)));
        timerBar.add(messageLabel);
        timerBar.add(playerTimerLabel);
        timerBar.add(aiTimerLabel);
        add(timerBar, BorderLayout.NORTH);

        // 右侧控制区
        JPanel right = new JPanel();
        right.setBackground(new Color(247, 206, 120));
        right.setBorder(BorderFactory.createEmptyBorder(18, 16, 18, 16));
        right.setLayout(new BoxLayout(right, BoxLayout.Y_AXIS));
        right.setPreferredSize(new Dimension(260, 560));

        status = new JLabel("落子：玩家(黑)");
        status.setFont(new Font("Microsoft YaHei", Font.BOLD, 18));
        status.setForeground(new Color(70,45,20));
        status.setAlignmentX(Component.CENTER_ALIGNMENT);
        right.add(status);
        right.add(Box.createVerticalStrut(12));

        modeBtn = createControlButton("切换到 PVP");
        diffBox = new JComboBox<>(new String[]{"简单(防守)", "中等(平衡)", "困难(进攻)"});
        diffBox.setSelectedIndex(difficulty);
        diffBox.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
        diffBox.setAlignmentX(Component.CENTER_ALIGNMENT);

        newBtn     = createControlButton("新对局");
        undoBtn    = createControlButton("悔棋");
        saveBtn    = createControlButton("存盘");
        loadBtn    = createControlButton("读盘");
        switchBtn  = createControlButton("切换先手");
        demoBtn    = createControlButton("演示模式");
        historyBtn = createControlButton("历史对局");

        right.add(modeBtn);     right.add(Box.createVerticalStrut(10));
        right.add(new JLabel("AI 难度(仅PVE)"){{
            setFont(new Font("Microsoft YaHei", Font.BOLD, 13));
            setAlignmentX(Component.CENTER_ALIGNMENT);
            setForeground(new Color(90,60,30));
        }});
        right.add(Box.createVerticalStrut(6));
        right.add(diffBox);     right.add(Box.createVerticalStrut(14));
        right.add(newBtn);      right.add(Box.createVerticalStrut(8));
        right.add(undoBtn);     right.add(Box.createVerticalStrut(8));
        right.add(saveBtn);     right.add(Box.createVerticalStrut(8));
        right.add(loadBtn);     right.add(Box.createVerticalStrut(8));
        right.add(switchBtn);   right.add(Box.createVerticalStrut(8));
        right.add(demoBtn);     right.add(Box.createVerticalStrut(8));
        right.add(historyBtn);  right.add(Box.createVerticalGlue());

        add(right, BorderLayout.EAST);

        // 事件
        modeBtn.addActionListener(e -> toggleMode());
        newBtn.addActionListener(e -> { stopDemoIfRunning(); reset(); });
        undoBtn.addActionListener(e -> { if (!demoMode) undoOnePair(); });
        saveBtn.addActionListener(e -> saveGame());
        loadBtn.addActionListener(e -> { stopDemoIfRunning(); loadGame(); });
        switchBtn.addActionListener(e -> { stopDemoIfRunning(); toggleFirst(); });
        diffBox.addActionListener(e -> { difficulty = diffBox.getSelectedIndex(); updatePlayerTimerLabelForDifficulty(); });
        demoBtn.addActionListener(e -> toggleDemoMode());
        historyBtn.addActionListener(e -> new HistoryViewer(this, history).setVisible(true));

        // 玩家倒计时
        playerTimer = new javax.swing.Timer(100, e -> onPlayerTick());

        pack();
        setLocationRelativeTo(null);
        reset();
        applyModeWidgets();
    }

    private JButton createControlButton(String text) {
        JButton btn = new JButton(text);
        Dimension size = new Dimension(140, 42);
        btn.setPreferredSize(size);
        btn.setMinimumSize(size);
        btn.setMaximumSize(size);
        btn.setFont(new Font("Microsoft YaHei", Font.BOLD, 14));
        btn.setForeground(new Color(80,45,20));
        btn.setBackground(new Color(255,230,180));
        btn.setFocusPainted(false);
        btn.setBorder(BorderFactory.createLineBorder(new Color(170,120,60), 2, true));
        btn.setAlignmentX(Component.CENTER_ALIGNMENT);
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        btn.addMouseListener(new MouseAdapter() {
            @Override public void mouseEntered(MouseEvent e) { btn.setBackground(new Color(255,240,200)); }
            @Override public void mouseExited (MouseEvent e) { btn.setBackground(new Color(255,230,180)); }
            @Override public void mousePressed(MouseEvent e)  { btn.setBackground(new Color(255,215,150)); }
            @Override public void mouseReleased(MouseEvent e) { btn.setBackground(new Color(255,240,200)); }
        });
        return btn;
    }

    // ==================== 模式与复位 ====================

    private void toggleMode() {
        stopDemoIfRunning();
        gameMode = (gameMode == GameMode.PVE) ? GameMode.PVP : GameMode.PVE;
        applyModeWidgets();
        reset();
    }

    private void applyModeWidgets() {
        boolean pve = (gameMode == GameMode.PVE);
        modeBtn.setText(pve ? "切换到 PVP" : "切换到 PVE");
        diffBox.setEnabled(pve);
        demoBtn.setEnabled(pve);
        aiTimerLabel.setText(pve ? "AI: 待机" : "AI: 已禁用");
        aiTimerLabel.setForeground(pve ? new Color(30,30,30) : new Color(130,130,130));
    }

    private void reset() {
        for (int i = 0; i < SIZE; i++) Arrays.fill(board[i], EMPTY);
        moves.clear();
        gameOver = false;
        messageLabel.setText("");
        freezePaint = false; paintSnapshot = null;
        clearHeat(threatHeatHumanVsAI);
        clearHeat(threatHeatAI_Black);
        clearHeat(threatHeatAI_White);
        history.startStopwatch();

        if (gameMode == GameMode.PVE) {
            playerTurn = playerStarts;
            status.setText(playerTurn ? "落子：玩家(黑)" : "AI 先手中...");
            updatePlayerTimerLabelForDifficulty();
            if (playerTurn) startPlayerTimer(); else aiMove();
        } else {
            stopPlayerTimerSafe();
            currentColor = playerStarts ? BLACK : WHITE;
            status.setText(currentColor == BLACK ? "轮到：黑方" : "轮到：白方");
            playerTimerLabel.setText(currentColor == BLACK ? "黑方准备落子" : "白方准备落子");
            playerTimerLabel.setForeground(new Color(60,60,60));
        }
        boardPanel.revalidate();
        boardPanel.repaint();
    }

    private void toggleFirst() {
        playerStarts = !playerStarts;
        JOptionPane.showMessageDialog(this,
                (gameMode == GameMode.PVE)
                        ? (playerStarts ? "玩家先手" : "电脑先手")
                        : (playerStarts ? "黑方先手" : "白方先手"));
        reset();
    }

    private void undoOnePair() {
        if (moves.isEmpty()) return;

        if (gameMode == GameMode.PVP) {
            Point last = moves.remove(moves.size() - 1);
            board[last.x][last.y] = EMPTY;
            gameOver = false;
            currentColor = (moves.size() % 2 == 0) ? (playerStarts ? BLACK : WHITE)
                    : ((playerStarts ? BLACK : WHITE) == BLACK ? WHITE : BLACK);
            status.setText(currentColor == BLACK ? "轮到：黑方" : "轮到：白方");
            boardPanel.repaint();
            return;
        }

        int cnt = Math.min(2, moves.size());
        while (cnt-- > 0) {
            Point p = moves.remove(moves.size() - 1);
            board[p.x][p.y] = EMPTY;
        }
        gameOver = false;
        playerTurn = true;
        status.setText("落子：玩家(黑)");
        boardPanel.repaint();
        startPlayerTimer();
    }

    // ==================== 存读盘 ====================

    private void saveGame() {
        try (PrintWriter pw = new PrintWriter("gomoku_save.txt")) {
            // 模式/先手/难度元数据
            pw.println("#MODE " + gameMode);
            pw.println("#STARTS " + (playerStarts ? "BLACK" : "WHITE"));
            pw.println("#DIFF " + difficulty);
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
            gameOver = false;

            while (sc.hasNext()) {
                if (sc.hasNext("#MODE")) { sc.next(); gameMode = GameMode.valueOf(sc.next()); continue; }
                if (sc.hasNext("#STARTS")) { sc.next(); playerStarts = "BLACK".equals(sc.next()); continue; }
                if (sc.hasNext("#DIFF")) { sc.next(); difficulty = Integer.parseInt(sc.next()); diffBox.setSelectedIndex(difficulty); continue; }
                int x = sc.nextInt(), y = sc.nextInt();
                int color = (moves.size() % 2 == 0) ? BLACK : WHITE;
                board[x][y] = color; moves.add(new Point(x, y));
            }
            applyModeWidgets();
            if (gameMode == GameMode.PVE) {
                playerTurn = true;
                status.setText("落子：玩家(黑)");
                startPlayerTimer();
            } else {
                currentColor = (moves.size() % 2 == 0) ? (playerStarts ? BLACK : WHITE)
                        : ((playerStarts ? BLACK : WHITE) == BLACK ? WHITE : BLACK);
                status.setText(currentColor == BLACK ? "轮到：黑方" : "轮到：白方");
                playerTimerLabel.setText(currentColor == BLACK ? "黑方准备落子" : "白方准备落子");
            }
            boardPanel.revalidate();
            boardPanel.repaint();
        } catch (Exception e) {
            JOptionPane.showMessageDialog(this, "读取失败: " + e.getMessage());
        }
    }

    // ==================== 计时器（PVE） ====================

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
        if (gameMode != GameMode.PVE) { stopPlayerTimerSafe(); return; }
        int secs = PLAYER_TIME_SEC[difficulty];
        if (secs >= 1_000_000) { stopPlayerTimerSafe(); updatePlayerTimerLabelForDifficulty(); return; }
        playerDeadlineMillis = System.currentTimeMillis() + secs * 1000L;
        playerTimer.start();
        onPlayerTick();
    }

    private void onPlayerTick() {
        if (gameMode != GameMode.PVE || !playerTurn || gameOver || demoMode) {
            stopPlayerTimerSafe(); return;
        }
        long remain = playerDeadlineMillis - System.currentTimeMillis();
        if (remain <= 0) {
            stopPlayerTimerSafe();
            gameOver = true;
            status.setText("玩家超时，判负");
            messageLabel.setText("时间结束，玩家判负");
            history.finishAndStore(copyBoard(), "AI(白)", difficulty);
            boardPanel.repaint();
            return;
        }
        double s = remain / 1000.0;
        playerTimerLabel.setText(String.format("玩家计时: %.1fs", s));
        playerTimerLabel.setForeground(s <= 5.0 ? Color.RED : new Color(30, 30, 30));
        messageLabel.setText("");
    }

    private void stopPlayerTimerSafe() {
        if (playerTimer != null && playerTimer.isRunning()) playerTimer.stop();
    }

    // ==================== PVE：AI 下子 ====================

    private void aiMove() {
        if (gameMode != GameMode.PVE) return;

        new Thread(() -> {
            // 冻结渲染
            freezePaint = true;
            paintSnapshot = copyBoard();

            aiDeadlineNanos = System.nanoTime() + AI_TIME_SEC * 1_000_000_000L;
            SwingUtilities.invokeLater(() -> aiTimerLabel.setText("AI: 思考中..."));

            // Threat 记忆（对玩家威胁）
            updateThreatMemory(threatHeatHumanVsAI, BLACK);
            searchMaxColor = WHITE;
            evalThreatHeat = threatHeatHumanVsAI;

            long start = System.currentTimeMillis();
            Point move = computeAIMoveSmart();
            if (move == null) move = new Point(SIZE / 2, SIZE / 2);
            board[move.x][move.y] = WHITE;
            moves.add(move);
            boolean win = checkWin(move.x, move.y, WHITE);
            long used = System.currentTimeMillis() - start;

            // 解除冻结
            freezePaint = false; paintSnapshot = null;

            SwingUtilities.invokeLater(() -> {
                aiTimerLabel.setText(String.format("AI: %.2f 秒", used / 1000.0));
                if (win) {
                    gameOver = true;
                    status.setText("电脑胜利");
                    history.finishAndStore(copyBoard(), "AI(白)", difficulty);
                } else {
                    playerTurn = true;
                    status.setText("落子：玩家(黑)");
                    messageLabel.setText("");
                    if (!demoMode) startPlayerTimer();
                }
                boardPanel.repaint();
            });
        }, "AI-White").start();
    }

    // ==================== 演示（仅 PVE） ====================

    private void toggleDemoMode() {
        if (gameMode != GameMode.PVE) {
            JOptionPane.showMessageDialog(this, "演示模式仅在人机对战(PVE)下可用");
            return;
        }
        demoMode = !demoMode;
        if (demoMode) {
            stopPlayerTimerSafe();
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
        clearHeat(threatHeatAI_Black);
        clearHeat(threatHeatAI_White);
        demoThread = new Thread(() -> {
            boolean blackTurn = playerStarts;
            history.startStopwatch();
            while (demoMode && !gameOver) {
                if (blackTurn) {
                    // 黑方
                    freezePaint = true; paintSnapshot = copyBoard();
                    aiDeadlineNanos = System.nanoTime() + AI_TIME_SEC * 1_000_000_000L;
                    updateThreatMemory(threatHeatAI_Black, WHITE);
                    searchMaxColor = BLACK; evalThreatHeat = threatHeatAI_Black;
                    Point bm = computeAIMoveSmartForColor(BLACK);
                    if (bm == null) bm = new Point(SIZE / 2, SIZE / 2);
                    board[bm.x][bm.y] = BLACK; moves.add(bm);
                    freezePaint = false; paintSnapshot = null;
                    if (checkWin(bm.x, bm.y, BLACK)) {
                        gameOver = true;
                        SwingUtilities.invokeLater(() -> {
                            status.setText("演示结束：黑胜");
                            history.finishAndStore(copyBoard(), "黑(AI)", difficulty);
                            boardPanel.repaint();
                        });
                        break;
                    }
                } else {
                    // 白方
                    freezePaint = true; paintSnapshot = copyBoard();
                    aiDeadlineNanos = System.nanoTime() + AI_TIME_SEC * 1_000_000_000L;
                    updateThreatMemory(threatHeatAI_White, BLACK);
                    searchMaxColor = WHITE; evalThreatHeat = threatHeatAI_White;
                    Point wm = computeAIMoveSmartForColor(WHITE);
                    if (wm == null) wm = new Point(SIZE / 2, SIZE / 2);
                    board[wm.x][wm.y] = WHITE; moves.add(wm);
                    freezePaint = false; paintSnapshot = null;
                    if (checkWin(wm.x, wm.y, WHITE)) {
                        gameOver = true;
                        SwingUtilities.invokeLater(() -> {
                            status.setText("演示结束：白胜");
                            history.finishAndStore(copyBoard(), "白(AI)", difficulty);
                            boardPanel.repaint();
                        });
                        break;
                    }
                }
                blackTurn = !blackTurn;
                SwingUtilities.invokeLater(boardPanel::repaint);
                sleepQuiet(350);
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

    private static void sleepQuiet(long ms) { try { Thread.sleep(ms); } catch (InterruptedException ignored) {} }

    // ==================== Threat Memory ====================

    private void clearHeat(double[][] heat) { for (int i = 0; i < SIZE; i++) Arrays.fill(heat[i], 0.0); }

    private void updateThreatMemory(double[][] heat, int opponentColor) {
        for (int i = 0; i < SIZE; i++)
            for (int j = 0; j < SIZE; j++)
                heat[i][j] *= THREAT_DECAY;
        for (int x = 0; x < SIZE; x++)
            for (int y = 0; y < SIZE; y++)
                if (board[x][y] == EMPTY && countPatternPotential(x, y, opponentColor) >= 2)
                    heat[x][y] = Math.min(1.0, heat[x][y] + THREAT_BOOST);
    }

    private int applyThreatPenalty(int baseScore, double[][] heat) {
        double penalty = 0.0;
        for (int i = 0; i < SIZE; i++)
            for (int j = 0; j < SIZE; j++)
                penalty += heat[i][j] * THREAT_PENALTY_UNIT;
        return baseScore - (int)Math.round(penalty);
    }

    // ==================== 工具 &胜负判定 ====================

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

    // ==================== 棋盘 Panel（可滚动，宽度贴边） ====================

    private class BoardPanel extends JPanel implements Scrollable {
        BoardPanel() {
            setBackground(new Color(238,197,120));
            // 初始较大，便于窗口较小时出现滚动条
            int s = PADDING*2 + BASE_CELL*(SIZE-1);
            setPreferredSize(new Dimension(s, s));

            addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) {
                    if (gameOver || demoMode) return;
                    Point p = posToCell(e.getX(), e.getY());
                    if (p == null || board[p.x][p.y] != EMPTY) return;

                    if (gameMode == GameMode.PVP) {
                        // 当前颜色落子
                        board[p.x][p.y] = currentColor; moves.add(p);
                        if (checkWin(p.x,p.y,currentColor)) {
                            gameOver = true;
                            status.setText(currentColor == BLACK ? "黑方胜利" : "白方胜利");
                            history.finishAndStore(copyBoard(), currentColor == BLACK ? "黑方(玩家)" : "白方(玩家)", difficulty);
                            repaint();
                            return;
                        }
                        currentColor = (currentColor == BLACK) ? WHITE : BLACK;
                        status.setText(currentColor == BLACK ? "轮到：黑方" : "轮到：白方");
                        repaint();
                        return;
                    }

                    // PVE：玩家=黑
                    if (!playerTurn) return;
                    board[p.x][p.y] = BLACK; moves.add(p);
                    if (checkWin(p.x,p.y,BLACK)) {
                        gameOver = true;
                        status.setText("玩家胜利");
                        history.finishAndStore(copyBoard(), "玩家(黑)", difficulty);
                        repaint();
                        stopPlayerTimerSafe();
                        return;
                    }
                    playerTurn = false;
                    stopPlayerTimerSafe();
                    status.setText("AI 思考中...");
                    aiMove();
                }
            });
        }

        @Override protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g;
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

            int w = getWidth(), h = getHeight();
            // 宽度跟随视口，网格左右挨着界面边界；高度根据 preferredSize 决定（可出现纵向滚动）
            int cell = Math.max(18, (w - PADDING*2) / (SIZE - 1));
            int boardW = PADDING*2 + cell*(SIZE-1);

            // 居上布局（顶部和底部留同等内边距）
            int boardH = PADDING*2 + cell*(SIZE-1);

            // 网格
            g2.setColor(Color.DARK_GRAY);
            for (int i = 0; i < SIZE; i++) {
                int x = PADDING + i * cell;
                g2.drawLine(PADDING, PADDING + i*cell, PADDING + cell*(SIZE - 1), PADDING + i*cell);
                g2.drawLine(x, PADDING, x, PADDING + cell*(SIZE - 1));
            }

            // 星位
            int[] stars = {3,7,11};
            for (int sx: stars) for (int sy: stars)
                g2.fillOval(PADDING + sx*cell - 3, PADDING + sy*cell - 3, 6, 6);

            // 选用快照或实时棋盘
            int[][] drawBoard = (freezePaint && paintSnapshot != null) ? paintSnapshot : board;

            // 棋子半径与描边
            int r = Math.max(6, (int)(cell * 0.45));
            for (int i = 0; i < SIZE; i++)
                for (int j = 0; j < SIZE; j++)
                    if (drawBoard[i][j] != EMPTY) {
                        int cx = PADDING + i * cell, cy = PADDING + j * cell;
                        if (drawBoard[i][j] == BLACK) {
                            g2.setColor(Color.BLACK);
                            g2.fillOval(cx - r, cy - r, r*2, r*2);
                        } else {
                            g2.setColor(Color.WHITE);
                            g2.fillOval(cx - r, cy - r, r*2, r*2);
                            g2.setColor(Color.BLACK);
                            g2.drawOval(cx - r, cy - r, r*2, r*2);
                        }
                    }

            // 高亮最后一步(红框框）
            if (!moves.isEmpty()) {
                Point last = moves.get(moves.size() - 1);
                int cx = PADDING + last.x * cell, cy = PADDING + last.y * cell;
                g2.setColor(Color.RED);
                g2.drawRect(cx - r - 2, cy - r - 2, r*2 + 4, r*2 + 4);
            }

            // 更新 preferredSize 使纵向滚动更丝滑
            int prefer = PADDING*2 + cell*(SIZE-1);
            Dimension cur = getPreferredSize();
            if (cur.height != prefer) {
                setPreferredSize(new Dimension(boardW, boardH));
                revalidate(); // 让 JScrollPane 及时感知高度变化
            }
        }

        private Point posToCell(int mx, int my) {
            int w = getWidth();
            int cell = Math.max(18, (w - PADDING*2) / (SIZE - 1));
            int xi = Math.round((mx - PADDING) / (float) cell);
            int yi = Math.round((my - PADDING) / (float) cell);
            if (xi < 0 || yi < 0 || xi >= SIZE || yi >= SIZE) return null;
            int cx = PADDING + xi*cell, cy = PADDING + yi*cell;
            if (Math.max(Math.abs(mx - cx), Math.abs(my - cy)) <= cell / 2) return new Point(xi, yi);
            return null;
        }

        // Scrollable：宽度跟随ui，必要时出现纵向滚动条
        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle visibleRect, int orientation, int direction) { return 24; }
        @Override public int getScrollableBlockIncrement(Rectangle visibleRect, int orientation, int direction) { return visibleRect.height - 48; }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }

    // ==================== AI / 搜索与评估 ====================

    private static int opponentOf(int color){ return color==BLACK? WHITE: BLACK; }

    private Point computeAIMoveSmart() {
        // 直接赢/挡
        Point win = findWinningMove(WHITE); if (win != null) return win;
        Point block = findWinningMove(BLACK); if (block != null) return block;
        // 双活三/造势
        Point dbl3 = findDoubleThreeCell(WHITE); if (dbl3 != null) return dbl3;
        Point pattern = findAggressivePatternMove(WHITE); if (pattern != null) return pattern;

        // 正常搜索（时间限制）
        int bestScore = Integer.MIN_VALUE; Point best = null;
        List<Point> cand = genCandidates();
        if (cand.isEmpty()) return new Point(SIZE/2, SIZE/2);
        for (Point p : cand) {
            if (System.nanoTime() >= aiDeadlineNanos) break;
            board[p.x][p.y] = WHITE;
            int sc = checkWin(p.x,p.y,WHITE) ? Integer.MAX_VALUE/16
                    : alphabetaIterative(DEPTH[difficulty], Integer.MIN_VALUE/4, Integer.MAX_VALUE/4, false);
            board[p.x][p.y] = EMPTY;
            if (sc > bestScore) { bestScore = sc; best = p; }
        }
        return best != null ? best : cand.get(new Random().nextInt(cand.size()));
    }

    // 演示模式任意颜色
    private Point computeAIMoveSmartForColor(int color) {
        int foe = opponentOf(color);
        Point win = findWinningMove(color); if (win != null) return win;
        Point block = findWinningMove(foe); if (block != null) return block;
        Point dbl3 = findDoubleThreeCell(color); if (dbl3 != null) return dbl3;
        Point pattern = findAggressivePatternMove(color); if (pattern != null) return pattern;

        int bestScore = Integer.MIN_VALUE; Point best = null;
        List<Point> cand = genCandidates();
        if (cand.isEmpty()) return new Point(SIZE/2, SIZE/2);
        for (Point p : cand) {
            if (System.nanoTime() >= aiDeadlineNanos) break;
            board[p.x][p.y] = color;
            int sc = checkWin(p.x,p.y,color) ? Integer.MAX_VALUE/16
                    : alphabetaIterative(DEPTH[difficulty], Integer.MIN_VALUE/4, Integer.MAX_VALUE/4, false);
            board[p.x][p.y] = EMPTY;
            if (sc > bestScore) { bestScore = sc; best = p; }
        }
        return best != null ? best : cand.get(new Random().nextInt(cand.size()));
    }

    private int alphabetaIterative(int depth, int alpha, int beta, boolean maxTurn) {
        if (System.nanoTime() >= aiDeadlineNanos || depth == 0) return evaluateDynamic();
        List<Point> cand = genCandidates();
        if (cand.isEmpty()) return evaluateDynamic();

        int me  = searchMaxColor;
        int foe = opponentOf(me);

        if (maxTurn) {
            int val = Integer.MIN_VALUE/4;
            for (Point p : cand) {
                if (System.nanoTime() >= aiDeadlineNanos) break;
                board[p.x][p.y] = me;
                int sc = checkWin(p.x,p.y,me) ? Integer.MAX_VALUE/16
                        : alphabetaIterative(depth-1, alpha, beta, false);
                board[p.x][p.y] = EMPTY;
                if (sc > val) val = sc;
                if (val > alpha) alpha = val;
                if (alpha >= beta) break;
            }
            return val;
        } else {
            int val = Integer.MAX_VALUE/4;
            for (Point p : cand) {
                if (System.nanoTime() >= aiDeadlineNanos) break;
                board[p.x][p.y] = foe;
                int sc = checkWin(p.x,p.y,foe) ? Integer.MIN_VALUE/16
                        : alphabetaIterative(depth-1, alpha, beta, true);
                board[p.x][p.y] = EMPTY;
                if (sc < val) val = sc;
                if (val < beta) beta = val;
                if (alpha >= beta) break;
            }
            return val;
        }
    }

    private int evaluateDynamic() {
        int me  = searchMaxColor;
        int foe = opponentOf(me);
        int totalStones = moves.size();
        double phase = totalStones < 20 ? 0.5 : totalStones < 60 ? 1.0 : 1.5;
        int atk = evaluateFor(me, true);
        int def = evaluateFor(foe, false);
        int base = (int)(atk * ATTACK_W[difficulty] * phase - def * DEFENSE_W[difficulty]);
        if (evalThreatHeat != null) base = applyThreatPenalty(base, evalThreatHeat);
        return base;
    }

    private int evaluateFor(int color, boolean offensive) {
        int score=0; int[][] dirs={{1,0},{0,1},{1,1},{1,-1}};
        for (int x=0;x<SIZE;x++) for (int y=0;y<SIZE;y++) if (board[x][y]==color)
            for (int[] d: dirs) score += scoreLine(x,y,d[0],d[1],color,offensive);
        return score;
    }

    private int scoreLine(int x,int y,int dx,int dy,int color, boolean offensive){
        if (inBoard(x-dx,y-dy) && board[x-dx][y-dy]==color) return 0;
        int cnt=1; int i=x+dx,j=y+dy; while(inBoard(i,j)&&board[i][j]==color){cnt++; i+=dx; j+=dy;}
        boolean o1 = openEnd(x,y,dx,dy,color);
        int i2=x-dx,j2=y-dy; while(inBoard(i2,j2)&&board[i2][j2]==color){cnt++; i2-=dx; j2-=dy;}
        boolean o2 = openEnd(x,y,-dx,-dy,color);
        int open=(o1?1:0)+(o2?1:0);

        if (cnt>=5) return 1_000_000;
        if (cnt==4) return open==2 ? 150_000 : 18_000;
        if (cnt==3) return open==2 ? (offensive? 14_000 : 7_000) : 900;
        if (cnt==2) return open==2 ? (offensive? 700 : 400) : 80;
        if (cnt==1 && open==2) return offensive? 20 : 10;
        return 0;
    }

    private int countPatternPotential(int x,int y,int color){
        int score=0; int[][] dirs={{1,0},{0,1},{1,1},{1,-1}};
        for(int[] d:dirs){
            int c=1+countDir(x,y,d[0],d[1],color)+countDir(x,y,-d[0],-d[1],color);
            boolean o1=openEnd(x,y,d[0],d[1],color);
            boolean o2=openEnd(x,y,-d[0],-d[1],color);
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

    // 修正：只判定“紧邻端点”是否为空
    private boolean openEnd(int x,int y,int dx,int dy,int color){
        int i=x+dx,j=y+dy;
        while(inBoard(i,j) && board[i][j]==color){ i+=dx; j+=dy; }
        return inBoard(i,j) && board[i][j]==EMPTY;
    }

    private Point findWinningMove(int color) {
        for (int i=0;i<SIZE;i++) for (int j=0;j<SIZE;j++) if (board[i][j]==EMPTY) {
            board[i][j]=color;
            boolean win = checkWin(i,j,color);
            board[i][j]=EMPTY;
            if (win) return new Point(i,j);
        }
        return null;
    }

    private Point findDoubleThreeCell(int color) {
        int[][] dirs = {{1,0},{0,1},{1,1},{1,-1}};
        for (int x=0;x<SIZE;x++) for (int y=0;y<SIZE;y++) if (board[x][y]==EMPTY) {
            board[x][y]=color;
            int count=0;
            for (int[] d: dirs) {
                int n = 1 + countDir(x,y,d[0],d[1],color) + countDir(x,y,-d[0],-d[1],color);
                boolean o1 = openEnd(x,y,d[0],d[1],color);
                boolean o2 = openEnd(x,y,-d[0],-d[1],color);
                if (n==3 && o1 && o2) count++;
            }
            board[x][y]=EMPTY;
            if (count>=2) return new Point(x,y);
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

        // —— 候选排序：靠中心 + 高威胁热度优先 —— //
        final double[][] heat = (evalThreatHeat != null) ? evalThreatHeat : new double[SIZE][SIZE];
        out.sort(Comparator.<Point>comparingInt(p -> Math.abs(p.x-SIZE/2)+Math.abs(p.y-SIZE/2))
                .thenComparingDouble((Point p) -> -heat[p.x][p.y]));
        return out;
    }

    // ==================== 历史记录 ====================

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
        private final java.util.List<HistoryEntry> entries = new ArrayList<>();
        private Instant start;
        void startStopwatch() { start = Instant.now(); }
        void finishAndStore(int[][] snap, String winner, int diff) {
            long dur = start == null ? 0L : Duration.between(start, Instant.now()).toMillis();
            entries.add(new HistoryEntry(snap, winner, diff, dur));
        }
        java.util.List<HistoryEntry> all() { return entries; }
        long countPlayerWins() { return entries.stream().filter(e -> e.winner.contains("玩家")).count(); }
        long countAIWins() { return entries.stream().filter(e -> e.winner.contains("AI") || e.winner.contains("电脑")).count(); }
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

            java.util.List<HistoryEntry> all = history.all();
            if (all.isEmpty()) {
                JLabel empty = new JLabel("暂无对局记录", SwingConstants.CENTER);
                empty.setBorder(BorderFactory.createEmptyBorder(16,16,16,16));
                add(empty, BorderLayout.CENTER);
            } else {
                JPanel listPanel = new JPanel(new GridLayout(0,2,8,8));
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
                JScrollPane sp = new JScrollPane(listPanel);
                sp.getVerticalScrollBar().setUnitIncrement(48);
                add(sp, BorderLayout.CENTER);
            }

            JButton close = new JButton("关闭");
            close.addActionListener(ev -> dispose());
            JPanel south = new JPanel(new FlowLayout(FlowLayout.RIGHT));
            south.add(close);
            add(south, BorderLayout.SOUTH);

            setSize(820, 620);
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

    // ==================== 入口 ====================

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new GomokuGUIadvanced_v7().setVisible(true));
    }
}
