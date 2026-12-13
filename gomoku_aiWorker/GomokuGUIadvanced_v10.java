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
 * Gomoku 五子棋 —— v10（整合修正版）
 * ============================================================
 *
 * 
 * 1) 修复缺失方法：genFallback()。
 * 2) 把“活三(□ XXX □)”纳入威胁体系：
 *    - openThreeBlockPoints(color)：识别对手已有活三的两端拦截点；
 *    - 候选前置 + 根层安全过滤 + Threat Extension；
 *    -> 解决“我下活三 AI 不堵”的问题。
 * 3) 安全进攻下的“潜在威胁软干扰”：
 *    - isSafeToAttack(myColor)：无 立赢/一步活四/活三 才算安全；
 *    - latentInterferenceSquares(opp)：对手一手能造 活三/冲四/（简化）分叉 的落点集合；
 *    - 根层评分对落在该集合内的着法加小额奖励（不影响硬防守优先级）。
 * 4) 保持 Beta 幽灵主线显示（带颜色、最优路径改善时刷新、30ms 节流）。
 */

public class GomokuGUIadvanced_v10 extends JFrame {

    // ======= 棋盘/常量 =======
    static final int SIZE = 15, CELL = 36, PADDING = 30, STONE = 16;
    static final int PANEL_W = PADDING * 2 + CELL * (SIZE - 1);
    static final int PANEL_H = PADDING * 2 + CELL * (SIZE - 1);
    static final int EMPTY = 0, BLACK = 1, WHITE = 2;

    // 右栏统一尺寸
    static final int SIDE_W = 180;
    static final Dimension SIDE_BTN = new Dimension(SIDE_W, 42);

    // ======= 难度/时间（无 Beta 档）=======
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

    // ======= Beta 幽灵路径（Move 带颜色）=======
    static class Move { final Point p; final int color; Move(Point p,int c){ this.p=p; this.color=c; } }
    private volatile boolean showBetaOverlay = false;               // 总开关
    private volatile boolean aiThinking = false;                    // AI 是否思考中
    private volatile List<Move> betaPath = Collections.synchronizedList(new ArrayList<>());
    private volatile long betaTouchNanos = 0L;                      // 叠加刷新节流（纳秒）

    // ======= 威胁/安全/软干扰参数 =======
    private static final int PENALTY_SEVERE      = 200_000;   // 未阻断一步活四
    private static final int PENALTY_LOSE_NOW    = 1_000_000; // 走后对手立赢
    private static final int PENALTY_OPEN_THREE  = 120_000;   // 未覆盖对手活三
    private static final long TIME_MARGIN_NS     = 10_000_000L; // 10ms 留给安全扫描

    private static final int W_INTERFERE         = 4_000;     // 软干扰奖励（小分）
    private static final int SOFT_SCAN_RADIUS    = 2;         // 只在对手棋子近邻扫描潜在威胁

    public GomokuGUIadvanced_v10() {
        super("Gomoku — 五子棋 v10");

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

        diffBox = new JComboBox<>(new String[]{"简单(防守)", "中等(平衡)", "困难(进攻)"}); // 无 Beta 档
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

            final boolean winF = win;
            final long usedF = used;
            SwingUtilities.invokeLater(() -> {
                aiTimerLabel.setText(String.format("AI: %.2f 秒", usedF / 1000.0));
                if (winF) {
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
                for (Move m : new ArrayList<>(betaPath)) {
                    if (!inBoard(m.p.x, m.p.y)) continue;
                    int cx = ox + m.p.x * cell, cy = oy + m.p.y * cell;
                    int r = Math.max(6, Math.min(20, cell/2 - 2));
                    if (m.color == WHITE) { // 白
                        g3.setColor(Color.WHITE);
                        g3.fillOval(cx - r, cy - r, r*2, r*2);
                        g3.setColor(Color.BLACK); g3.drawOval(cx - r, cy - r, r*2, r*2);
                    } else {                // 黑
                        g3.setColor(Color.BLACK);
                        g3.fillOval(cx - r, cy - r, r*2, r*2);
                    }
                    g3.setComposite(AlphaComposite.SrcOver);
                    g3.setFont(getFont().deriveFont(Font.BOLD, Math.max(10, r)));
                    g3.setColor(new Color(200,40,40));
                    String s = String.valueOf(++idx);
                    FontMetrics fm = g3.getFontMetrics();
                    g3.drawString(s, cx - fm.stringWidth(s)/2, cy + fm.getAscent()/2 - 2);
                    g3.setComposite(ac);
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

    // ---- 幽灵主线更新（仅最优改善/30ms 节流）----
    private void betaOverlaySetPath(Deque<Move> path) {
        if (!showBetaOverlay || !aiThinking) return;
        long now = System.nanoTime();
        if (now - betaTouchNanos < 30_000_000L) return; // 30ms
        betaTouchNanos = now;
        betaPath = new ArrayList<>(path);
        SwingUtilities.invokeLater(boardPanel::repaint);
    }

    // ---------- 根层白方（最大化） ----------
    private Point computeAIMoveSmart() {
        // 先做短路：即杀/挡杀/造势
        Point win = findWinningMove(WHITE); if (win != null) return win;
        Point block = findWinningMove(BLACK); if (block != null) return block;
        Point pattern = findAggressivePatternMove(WHITE); if (pattern != null) return pattern;

        int alpha = Integer.MIN_VALUE/4, beta = Integer.MAX_VALUE/4;
        Point best = null; int bestScore = Integer.MIN_VALUE/4;

        // 候选（加入防守前置）
        List<Point> cand = genCandidatesWithDefenseFront(WHITE);

        // “安全进攻”软干扰
        boolean safe = isSafeToAttack(WHITE);
        Set<Point> latentOpp = safe ? latentInterferenceSquares(BLACK) : Collections.emptySet();

        for (int d = 1; d <= DEPTH[difficulty]; d++) {
            if (System.nanoTime() + TIME_MARGIN_NS >= aiDeadlineNanos) break;

            Point iterBest = null; int iterScore = Integer.MIN_VALUE/4;
            // 迭代深度：使用 PV move 置顶
            List<Point> layerCand = new ArrayList<>(cand);
            if (best != null && layerCand.remove(best)) layerCand.add(0, best);

            for (Point p : layerCand) {
                if (System.nanoTime() + TIME_MARGIN_NS >= aiDeadlineNanos) break;

                Deque<Move> path = new ArrayDeque<>();
                path.addLast(new Move(p, WHITE));

                board[p.x][p.y] = WHITE;
                int sc = checkWin(p.x,p.y,WHITE) ? Integer.MAX_VALUE/16
                        : alphabeta(d-1, alpha, beta, false, 1, path); // 下一手黑

                // 根层安全过滤：走后对手威胁
                if (System.nanoTime() + TIME_MARGIN_NS < aiDeadlineNanos) {
                    int opp = BLACK;
                    int loseNow = winningMovesFor(opp).size();
                    if (loseNow > 0) sc -= PENALTY_LOSE_NOW;
                    else {
                        int o4 = openFourCreationMoves(opp).size();
                        if (o4 > 0) sc -= PENALTY_SEVERE;
                        else {
                            int o3 = openThreeBlockPoints(opp).size();
                            if (o3 > 0) sc -= PENALTY_OPEN_THREE;
                        }
                    }
                }

                // 安全进攻 → 软干扰奖励
                if (safe && latentOpp.contains(p)) sc += W_INTERFERE;

                board[p.x][p.y] = EMPTY;

                if (sc > iterScore) {
                    iterScore = sc; iterBest = p;
                    // 最优主线改善时刷新幽灵
                    betaOverlaySetPath(path);
                }
                if (iterScore > alpha) alpha = iterScore;
                if (alpha >= beta) break;
            }

            if (iterBest != null) { best = iterBest; bestScore = iterScore; }
            if (bestScore >= 900_000) break; // 几乎确定胜局
        }
        return best != null ? best : genFallback();
    }

    // ---------- 根层任意颜色（白=最大化，黑=最小化） ----------
    private Point computeAIMoveSmartForColor(int color) {
        int foe = (color == BLACK ? WHITE : BLACK);
        Point win = findWinningMove(color); if (win != null) return win;
        Point block = findWinningMove(foe); if (block != null) return block;
        Point pattern = findAggressivePatternMove(color); if (pattern != null) return pattern;

        int alpha = Integer.MIN_VALUE/4, beta = Integer.MAX_VALUE/4;
        Point best = null; int bestScore = (color==WHITE) ? Integer.MIN_VALUE/4 : Integer.MAX_VALUE/4;

        List<Point> cand = genCandidatesWithDefenseFront(color);

        boolean safe = isSafeToAttack(color);
        Set<Point> latentOpp = safe ? latentInterferenceSquares(foe) : Collections.emptySet();

        for (int d = 1; d <= DEPTH[difficulty]; d++) {
            if (System.nanoTime() + TIME_MARGIN_NS >= aiDeadlineNanos) break;

            Point iterBest = null; int iterScore = (color==WHITE) ? Integer.MIN_VALUE/4 : Integer.MAX_VALUE/4;
            List<Point> layerCand = new ArrayList<>(cand);
            if (best != null && layerCand.remove(best)) layerCand.add(0, best);

            for (Point p : layerCand) {
                if (System.nanoTime() + TIME_MARGIN_NS >= aiDeadlineNanos) break;

                Deque<Move> path = new ArrayDeque<>();
                path.addLast(new Move(p, color));

                board[p.x][p.y] = color;

                int sc;
                if (checkWin(p.x,p.y,color)) {
                    sc = (color==WHITE ? Integer.MAX_VALUE/16 : Integer.MIN_VALUE/16);
                } else {
                    boolean nextIsWhite = (color == BLACK);
                    sc = alphabeta(d-1, alpha, beta, nextIsWhite, 1, path);
                }

                // 根层安全过滤
                if (System.nanoTime() + TIME_MARGIN_NS < aiDeadlineNanos) {
                    int opp = foe;
                    int loseNow = winningMovesFor(opp).size();
                    if (loseNow > 0) sc += (color==WHITE ? -PENALTY_LOSE_NOW : +PENALTY_LOSE_NOW);
                    else {
                        int o4 = openFourCreationMoves(opp).size();
                        if (o4 > 0) sc += (color==WHITE ? -PENALTY_SEVERE : +PENALTY_SEVERE);
                        else {
                            int o3 = openThreeBlockPoints(opp).size();
                            if (o3 > 0) sc += (color==WHITE ? -PENALTY_OPEN_THREE : +PENALTY_OPEN_THREE);
                        }
                    }
                }

                // 安全进攻 → 软干扰奖励
                if (safe && latentOpp.contains(p)) sc += (color==WHITE ? W_INTERFERE : -W_INTERFERE);

                board[p.x][p.y] = EMPTY;

                boolean improved = (color==WHITE) ? (sc > iterScore) : (sc < iterScore);
                if (improved) {
                    iterScore = sc; iterBest = p;
                    betaOverlaySetPath(path);
                }
                if (color==WHITE) {
                    if (iterScore > alpha) alpha = iterScore;
                } else {
                    if (iterScore < beta) beta = iterScore;
                }
                if (alpha >= beta) break;
            }
            if (iterBest != null) { best = iterBest; bestScore = iterScore; }
            if ((color==WHITE && bestScore >= 900_000) ||
                (color==BLACK && bestScore <= -900_000)) break;
        }
        return best != null ? best : genFallback();
    }

    // ---------- Alpha-Beta（maxTurn=true 表示“白走”） + Threat Extension ----------
    private int alphabeta(int depth, int alpha, int beta, boolean maxTurn, int ply, Deque<Move> path) {
        if (System.nanoTime() + TIME_MARGIN_NS >= aiDeadlineNanos || depth == 0) return evaluateDynamic();

        // 选择性扩展：到动方若存在严重威胁（立赢/一步活四/活三），不减深度
        int side = maxTurn ? WHITE : BLACK;
        boolean serious = hasSeriousThreat(side);
        int nextDepth = serious ? depth : (depth - 1);

        List<Point> cand = genCandidates();
        if (cand.isEmpty()) return evaluateDynamic();

        if (maxTurn) { // 白（最大化）
            int val = Integer.MIN_VALUE/4;
            for (Point p : cand) {
                if (System.nanoTime() + TIME_MARGIN_NS >= aiDeadlineNanos) break;

                path.addLast(new Move(p, WHITE));

                board[p.x][p.y] = WHITE;
                int sc = checkWin(p.x,p.y,WHITE) ? Integer.MAX_VALUE/16
                        : alphabeta(nextDepth, alpha, beta, false, ply+1, path);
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
                if (System.nanoTime() + TIME_MARGIN_NS >= aiDeadlineNanos) break;

                path.addLast(new Move(p, BLACK));

                board[p.x][p.y] = BLACK;
                int sc = checkWin(p.x,p.y,BLACK) ? Integer.MIN_VALUE/16
                        : alphabeta(nextDepth, alpha, beta, true, ply+1, path);
                board[p.x][p.y] = EMPTY;

                path.removeLast();

                if (sc < val) val = sc;
                if (val < beta) beta = val;
                if (alpha >= beta) break;
            }
            return val;
        }
    }

    // ---------- 评估 ----------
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
        if (cnt==4) return open==2 ? 150_000 : 18_000;                 // 活四 / 冲四
        if (cnt==3) return open==2 ? (offensive? 14_000 : 7_000) : 900; // 活三 / 眠三
        if (cnt==2) return open==2 ? (offensive? 700 : 400) : 80;       // 活二
        if (cnt==1 && open==2) return offensive? 20 : 10;               // 星位潜力
        return 0;
    }

    // ---------- 轻量战术：即杀/挡杀/造势 ----------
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

    // ---------- 候选生成 + 防守前置 ----------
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
    private List<Point> genCandidatesWithDefenseFront(int myColor) {
        int opp = (myColor==WHITE? BLACK: WHITE);
        List<Point> base = genCandidates();

        Set<Point> urgent = new LinkedHashSet<>();
        urgent.addAll(winningMovesFor(opp));         // 对手立赢点
        urgent.addAll(openFourCreationMoves(opp));   // 对手一步造活四
        urgent.addAll(openThreeBlockPoints(opp));    // 对手已有活三的两端拦截点

        // 合并（去重、前置）
        List<Point> merged = new ArrayList<>(urgent);
        for (Point p : base) if (!urgent.contains(p)) merged.add(p);
        return merged;
    }

    // ---------- 威胁检测与安全/扩展 ----------

    // 1) 对手“立即赢”的落点（下一手成五）
    private List<Point> winningMovesFor(int color) {
        List<Point> res = new ArrayList<>();
        for (int i=0;i<SIZE;i++) for (int j=0;j<SIZE;j++) if (board[i][j]==EMPTY) {
            board[i][j] = color;
            if (checkWin(i,j,color)) res.add(new Point(i,j));
            board[i][j] = EMPTY;
        }
        return res;
    }

    // 2) “一步造活四”的落点（等价：当前盘面存在真活三的延长位）
    private List<Point> openFourCreationMoves(int color) {
        List<Point> res = new ArrayList<>();
        int[][] dirs={{1,0},{0,1},{1,1},{1,-1}};
        for (int x=0;x<SIZE;x++) for (int y=0;y<SIZE;y++) if (board[x][y]==EMPTY) {
            board[x][y] = color;
            boolean ok = false;
            for (int[] d: dirs) if (isOpenFourCenteredAt(x,y,d[0],d[1],color)) { ok=true; break; }
            board[x][y] = EMPTY;
            if (ok) res.add(new Point(x,y));
        }
        return res;
    }
    // 放下 (x,y) 后，该方向是否构成“活四”（两端空）
    private boolean isOpenFourCenteredAt(int x,int y,int dx,int dy,int color){
        int cnt = 1 + count(x,y, dx,dy,color) + count(x,y, -dx,-dy,color);
        if (cnt != 4) return false;
        int lx=x, ly=y;
        while (inBoard(lx-dx,ly-dy) && board[lx-dx][ly-dy]==color){ lx-=dx; ly-=dy; }
        int rx=x, ry=y;
        while (inBoard(rx+dx,ry+dy) && board[rx+dx][ry+dy]==color){ rx+=dx; ry+=dy; }
        int ox = lx - dx, oy = ly - dy;
        int tx = rx + dx, ty = ry + dy;
        boolean openL = inBoard(ox,oy) && board[ox][oy]==EMPTY;
        boolean openR = inBoard(tx,ty) && board[tx][ty]==EMPTY;
        return openL && openR;
    }

    // 3) 对手已有“活三”的两端拦截点
    private Set<Point> openThreeBlockPoints(int color) {
        Set<Point> res = new LinkedHashSet<>();
        int[][] dirs = {{1,0},{0,1},{1,1},{1,-1}};
        for (int x = 0; x < SIZE; x++) {
            for (int y = 0; y < SIZE; y++) {
                if (board[x][y] != color) continue;
                for (int[] d : dirs) {
                    int dx = d[0], dy = d[1];
                    int px = x - dx, py = y - dy;
                    if (inBoard(px,py) && board[px][py] == color) continue; // 只算段首
                    int len = 1, ex = x, ey = y;
                    int i = x + dx, j = y + dy;
                    while (inBoard(i,j) && board[i][j] == color) {
                        len++; ex = i; ey = j;
                        i += dx; j += dy;
                    }
                    if (len == 3) {
                        int lx = x - dx, ly = y - dy;
                        int rx = ex + dx, ry = ey + dy;
                        if (inBoard(lx,ly) && inBoard(rx,ry)
                                && board[lx][ly] == EMPTY && board[rx][ry] == EMPTY) {
                            res.add(new Point(lx,ly));
                            res.add(new Point(rx,ry));
                        }
                    }
                }
            }
        }
        return res;
    }

    // 4) 是否存在严重威胁（用于 Threat Extension）
    private boolean hasSeriousThreat(int color) {
        if (System.nanoTime() + TIME_MARGIN_NS >= aiDeadlineNanos) return false;
        if (!winningMovesFor(color).isEmpty()) return true;         // 立赢
        if (!openFourCreationMoves(color).isEmpty()) return true;   // 一步活四
        if (!openThreeBlockPoints(color).isEmpty()) return true;    // 盘面有活三
        return false;
    }

    // ---------- 安全进攻判定 ----------
    private boolean isSafeToAttack(int myColor) {
        int opp = (myColor==WHITE? BLACK: WHITE);
        if (!winningMovesFor(opp).isEmpty()) return false;
        if (!openFourCreationMoves(opp).isEmpty()) return false;
        if (!openThreeBlockPoints(opp).isEmpty()) return false;
        return true;
    }

    // ---------- 潜在威胁“软干扰”集合（仅在安全时使用） ----------
    private Set<Point> latentInterferenceSquares(int oppColor) {
        Set<Point> res = new LinkedHashSet<>();
        // 仅扫描对手棋子近邻，降低开销
        List<Point> candidates = emptyNeighborsNearColor(oppColor, SOFT_SCAN_RADIUS);
        for (Point r : candidates) {
            if (board[r.x][r.y] != EMPTY) continue;
            boolean causeOpenThree = wouldCreateOpenThree(r.x, r.y, oppColor);
            boolean causeRushFour  = wouldCreateRushFour(r.x, r.y, oppColor);
            boolean causeOpenFour  = wouldCreateOpenFour(r.x, r.y, oppColor);
            // 软干扰目标：一手能造 活三/冲四/（更强的）活四
            if (causeOpenThree || causeRushFour || causeOpenFour) {
                res.add(r);
            }
            // （简化）“分叉前置位”：同一落点可触发 ≥2 种
            int kinds = 0;
            if (causeOpenThree) kinds++;
            if (causeRushFour)  kinds++;
            if (causeOpenFour)  kinds++; // 虽强但一般已不安全；留着不影响正确性
            if (kinds >= 2) res.add(r);
        }
        return res;
    }

    private List<Point> emptyNeighborsNearColor(int color, int radius) {
        boolean[][] mark = new boolean[SIZE][SIZE];
        List<Point> res = new ArrayList<>();
        for (int x=0;x<SIZE;x++) for (int y=0;y<SIZE;y++) if (board[x][y]==color) {
            for (int dx=-radius; dx<=radius; dx++)
                for (int dy=-radius; dy<=radius; dy++) {
                    int nx = x+dx, ny = y+dy;
                    if (!inBoard(nx,ny) || board[nx][ny]!=EMPTY) continue;
                    if (!mark[nx][ny]) { mark[nx][ny]=true; res.add(new Point(nx,ny)); }
                }
        }
        return res;
    }

    private boolean wouldCreateOpenThree(int x, int y, int color) {
        board[x][y] = color;
        boolean ok = existsOpenThree(color);
        board[x][y] = EMPTY;
        return ok;
    }
    private boolean existsOpenThree(int color) {
        int[][] dirs={{1,0},{0,1},{1,1},{1,-1}};
        for (int x=0;x<SIZE;x++) for (int y=0;y<SIZE;y++) if (board[x][y]==color)
            for (int[] d: dirs){
                int dx=d[0], dy=d[1];
                int px=x-dx, py=y-dy;
                if (inBoard(px,py) && board[px][py]==color) continue; // 段首
                int len=1, ex=x, ey=y;
                int i=x+dx, j=y+dy;
                while(inBoard(i,j) && board[i][j]==color){ len++; ex=i; ey=j; i+=dx; j+=dy; }
                if (len==3){
                    int lx = x - dx, ly = y - dy;
                    int rx = ex + dx, ry = ey + dy;
                    if (inBoard(lx,ly) && inBoard(rx,ry)
                            && board[lx][ly]==EMPTY && board[rx][ry]==EMPTY) return true;
                }
            }
        return false;
    }

    private boolean wouldCreateRushFour(int x, int y, int color) {
        board[x][y] = color;
        boolean ok = existsRushFour(color);
        board[x][y] = EMPTY;
        return ok;
    }
    private boolean existsRushFour(int color) {
        int[][] dirs={{1,0},{0,1},{1,1},{1,-1}};
        for (int x=0;x<SIZE;x++) for (int y=0;y<SIZE;y++) if (board[x][y]==color)
            for (int[] d: dirs){
                int dx=d[0], dy=d[1];
                int px=x-dx, py=y-dy;
                if (inBoard(px,py) && board[px][py]==color) continue; // 段首
                int len=1, ex=x, ey=y;
                int i=x+dx, j=y+dy;
                while(inBoard(i,j) && board[i][j]==color){ len++; ex=i; ey=j; i+=dx; j+=dy; }
                if (len==4){
                    int lx = x - dx, ly = y - dy;
                    int rx = ex + dx, ry = ey + dy;
                    int open = 0;
                    if (inBoard(lx,ly) && board[lx][ly]==EMPTY) open++;
                    if (inBoard(rx,ry) && board[rx][ry]==EMPTY) open++;
                    if (open==1) return true; // 冲四：单口四
                }
            }
        return false;
    }

    private boolean wouldCreateOpenFour(int x, int y, int color) {
        board[x][y] = color;
        boolean ok = existsOpenFour(color);
        board[x][y] = EMPTY;
        return ok;
    }
    private boolean existsOpenFour(int color) {
        int[][] dirs={{1,0},{0,1},{1,1},{1,-1}};
        for (int x=0;x<SIZE;x++) for (int y=0;y<SIZE;y++) if (board[x][y]==color)
            for (int[] d: dirs){
                if (isOpenFourCenteredAt(x,y,d[0],d[1],color)) return true;
            }
        return false;
    }

    // ---------- 兜底落子 ----------
    private Point genFallback() {
        try {
            List<Point> cand = genCandidates();
            for (Point p : cand) {
                if (inBoard(p.x, p.y) && board[p.x][p.y] == EMPTY) {
                    return p;
                }
            }
        } catch (Throwable ignore) {}
        int cx = SIZE / 2, cy = SIZE / 2;
        if (inBoard(cx, cy) && board[cx][cy] == EMPTY) return new Point(cx, cy);
        for (int i = 0; i < SIZE; i++)
            for (int j = 0; j < SIZE; j++)
                if (board[i][j] == EMPTY) return new Point(i, j);
        return new Point(cx, cy);
    }

    // =========================================================
    // ==================  AI 核心逻辑结束  =====================
    // =========================================================

    // ---------- 入口 ----------
    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new GomokuGUIadvanced_v10().setVisible(true));
    }
}

