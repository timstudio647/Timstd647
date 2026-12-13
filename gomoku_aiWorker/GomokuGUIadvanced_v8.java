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
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 合并版 v8
 * - UI：统一按钮、超时提示、Beta 难度、PVE/PVP 切换、可滚动棋盘
 * - AI：保留 v4/v3 评估与规则，在此基础上加入 迭代加深 + 愿望窗 + Killer/History + 关键威胁必选 + 静止搜索
 */
public class GomokuGUIadvanced_v8 extends JFrame {

    // --- Board/UI constants ---
    static final int SIZE = 15;
    // 基础画面参数：PADDING 用于棋盘边到网格的最小边距（尽量贴边，但留呼吸）
    static final int PADDING = 16;
    static final int STONE = 16; // 绘制半径
    static final int EMPTY = 0, BLACK = 1, WHITE = 2;

    // 固定首选网格步长（用于 preferred size），实际绘制会自适应当前 panel 尺寸
    static final int PREF_CELL = 36;
    static final int PREF_W = PADDING * 2 + PREF_CELL * (SIZE - 1);
    static final int PREF_H = PADDING * 2 + PREF_CELL * (SIZE - 1);

    // --- Difficulty & time rules ---
    // 0=Easy(defense, player ∞), 1=Normal(20s), 2=Hard(15s), 3=Beta(deeper)
    private int difficulty = 1;
    private final int[] ATTACK_W   = { 80, 100, 150, 170 };
    private final int[] DEFENSE_W  = {130, 100,  80,  90 };
    private final int[] DEPTH      = {  2,   3,   4,   5 }; // Beta 更深
    private final int[] CAND_RANGE = {  2,   2,   3,   3 };
    private final int[] PLAYER_TIME_SEC = {Integer.MAX_VALUE, 20, 15, 15};
    private final int[] AI_TIME_SEC_ARR = {12, 20, 25, 35};

    // --- UI widgets ---
    private BoardPanel boardPanel;
    private JScrollPane boardScroll;
    private JLabel status, aiTimerLabel, playerTimerLabel, messageLabel;
    private JButton newBtn, undoBtn, saveBtn, loadBtn, switchBtn, demoBtn, historyBtn, modeBtn;
    private JComboBox<String> diffBox;

    private enum GameMode { PVE, PVP }
    private GameMode gameMode = GameMode.PVE;

    private boolean humanAsBlack = true; // PVE：玩家是否执黑
    private int currentColorPVP = BLACK; // PVP：当前轮到谁
    private int startingColorPVP = BLACK;

    // --- Game state ---
    private final int[][] board = new int[SIZE][SIZE];
    private final java.util.List<Point> moves = new ArrayList<>();
    private boolean playerTurn = true;    // PVE 专用：是否轮到玩家
    private boolean gameOver = false;

    // --- Player timer (Swing) ---
    private javax.swing.Timer playerTimer;
    private long playerDeadlineMillis;

    // --- AI time budget (nanotime) ---
    private volatile long aiDeadlineNanos;

    // --- Demo mode (AI vs AI) ---
    private volatile boolean demoMode = false;
    private Thread demoThread;

    // --- History manager (in-memory) ---
    private final HistoryManager history = new HistoryManager();

    // --- Threat Memory（来自 v3） ---
    private final double[][] threatHeatHumanVsAI = new double[SIZE][SIZE]; // PVE 时 AI 记忆玩家威胁
    private final double[][] threatHeatAI_Black  = new double[SIZE][SIZE]; // 演示 黑方记忆
    private final double[][] threatHeatAI_White  = new double[SIZE][SIZE]; // 演示 白方记忆
    private static final double THREAT_DECAY = 0.90;
    private static final double THREAT_BOOST = 1.00;
    private static final int    THREAT_PENALTY_UNIT = 100;

    // --- Search-view parameters (for evaluation/alpha-beta) ---
    private int searchMaxColor = WHITE;         // 搜索的“最大化”方（PVE 白；演示可变）
    private double[][] evalThreatHeat = null;   // 评估时使用哪张威胁热度图

    // --- 搜索增强：迭代加深 + Killer Move + History + 愿望窗 + 静止搜索 ---
    private static final int MAX_PLY = 64;
    private Point[][] killerMoves = new Point[MAX_PLY][2]; // [ply][0..1]
    private int[][] historyScore = new int[SIZE][SIZE];
    private Integer lastRootScore = null; // 愿望窗中心参考

    public GomokuGUIadvanced_v8() {
        super("Gomoku — 五子棋 v8");

        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setLayout(new BorderLayout());

        // ==== 棋盘（可滚动，网格尽量贴近边缘） ====
        boardPanel = new BoardPanel();
        boardPanel.setPreferredSize(new Dimension(PREF_W, PREF_H));
        boardScroll = new JScrollPane(boardPanel,
                ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED);
        boardScroll.getVerticalScrollBar().setUnitIncrement(24);
        add(boardScroll, BorderLayout.CENTER);

        // ==== 顶部计时栏 ====
        JPanel timerBar = new JPanel();
        timerBar.setLayout(new BoxLayout(timerBar, BoxLayout.X_AXIS));
        timerBar.setOpaque(true);
        timerBar.setBackground(new Color(255, 244, 210));
        timerBar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, new Color(220, 190, 120)));

        messageLabel = new JLabel("  ");
        messageLabel.setFont(new Font("Microsoft YaHei", Font.BOLD, 16));
        messageLabel.setForeground(new Color(60, 60, 60));

        playerTimerLabel = new JLabel("玩家计时: ∞");
        playerTimerLabel.setFont(new Font("Microsoft YaHei", Font.BOLD, 16));
        playerTimerLabel.setForeground(new Color(30, 30, 30));

        aiTimerLabel = new JLabel("AI: 待机");
        aiTimerLabel.setFont(new Font("Microsoft YaHei", Font.BOLD, 16));
        aiTimerLabel.setForeground(new Color(30, 30, 30));

        timerBar.add(Box.createHorizontalStrut(12));
        timerBar.add(messageLabel);
        timerBar.add(Box.createHorizontalGlue());
        timerBar.add(playerTimerLabel);
        timerBar.add(Box.createHorizontalStrut(24));
        timerBar.add(aiTimerLabel);
        timerBar.add(Box.createHorizontalStrut(12));
        add(timerBar, BorderLayout.NORTH);

        // ==== 右侧控制栏 ====
        JPanel rightPanel = new JPanel();
        rightPanel.setBackground(new Color(247, 206, 120));
        rightPanel.setBorder(BorderFactory.createEmptyBorder(18, 18, 18, 18));
        rightPanel.setLayout(new BoxLayout(rightPanel, BoxLayout.Y_AXIS));
        rightPanel.setPreferredSize(new Dimension(240, 0));

        status = new JLabel("落子：玩家(黑)");
        status.setFont(new Font("Microsoft YaHei", Font.BOLD, 18));
        status.setForeground(new Color(70, 45, 20));
        status.setAlignmentX(Component.CENTER_ALIGNMENT);

        JLabel modeTitle = new JLabel("对战模式");
        modeTitle.setFont(new Font("Microsoft YaHei", Font.BOLD, 14));
        modeTitle.setForeground(new Color(90, 60, 30));
        modeTitle.setAlignmentX(Component.LEFT_ALIGNMENT);

        modeBtn = createControlButton("切换到 PVP");

        JLabel diffTitle = new JLabel("AI 难度(仅PVE)");
        diffTitle.setFont(new Font("Microsoft YaHei", Font.BOLD, 14));
        diffTitle.setForeground(new Color(90, 60, 30));
        diffTitle.setAlignmentX(Component.LEFT_ALIGNMENT);

        diffBox = new JComboBox<>(new String[]{"简单(防守)", "中等(平衡)", "困难(进攻)", "测试Beta(更深搜)"});
        diffBox.setSelectedIndex(difficulty);
        diffBox.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
        diffBox.setFont(new Font("Microsoft YaHei", Font.PLAIN, 14));
        diffBox.setBackground(new Color(255, 239, 200));
        diffBox.setForeground(new Color(70, 45, 20));
        diffBox.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(new Color(220, 180, 90), 1, true),
                BorderFactory.createEmptyBorder(4, 8, 4, 8)));
        diffBox.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        diffBox.setFocusable(false);
        diffBox.setAlignmentX(Component.LEFT_ALIGNMENT);

        newBtn = createControlButton("新对局");
        undoBtn = createControlButton("悔棋");
        saveBtn = createControlButton("存盘");
        loadBtn = createControlButton("读盘");
        switchBtn = createControlButton("切换先手");
        demoBtn = createControlButton("演示模式");
        historyBtn = createControlButton("历史对局");

        rightPanel.add(status);
        rightPanel.add(Box.createVerticalStrut(14));
        rightPanel.add(modeTitle);
        rightPanel.add(Box.createVerticalStrut(6));
        rightPanel.add(modeBtn);
        rightPanel.add(Box.createVerticalStrut(16));
        rightPanel.add(diffTitle);
        rightPanel.add(Box.createVerticalStrut(6));
        rightPanel.add(diffBox);
        rightPanel.add(Box.createVerticalStrut(16));
        rightPanel.add(newBtn);
        rightPanel.add(Box.createVerticalStrut(10));
        rightPanel.add(undoBtn);
        rightPanel.add(Box.createVerticalStrut(10));
        rightPanel.add(saveBtn);
        rightPanel.add(Box.createVerticalStrut(10));
        rightPanel.add(loadBtn);
        rightPanel.add(Box.createVerticalStrut(10));
        rightPanel.add(switchBtn);
        rightPanel.add(Box.createVerticalStrut(10));
        rightPanel.add(demoBtn);
        rightPanel.add(Box.createVerticalStrut(10));
        rightPanel.add(historyBtn);
        rightPanel.add(Box.createVerticalGlue());

        add(rightPanel, BorderLayout.EAST);

        // === actions ===
        modeBtn.addActionListener(e -> toggleMode());
        newBtn.addActionListener(e -> { stopDemoIfRunning(); reset(); });
        undoBtn.addActionListener(e -> { if (!demoMode) undoOne(); });
        saveBtn.addActionListener(e -> saveGame());
        loadBtn.addActionListener(e -> { stopDemoIfRunning(); loadGame(); });
        switchBtn.addActionListener(e -> { stopDemoIfRunning(); toggleFirst(); });
        diffBox.addActionListener(e -> { difficulty = diffBox.getSelectedIndex(); updatePlayerTimerLabelForDifficulty(); });
        demoBtn.addActionListener(e -> toggleDemoMode());
        historyBtn.addActionListener(e -> new HistoryViewer(this, history).setVisible(true));

        // player swing timer every 100ms
        playerTimer = new javax.swing.Timer(100, e -> onPlayerTick());

        applyModeSettings();
        pack();
        setLocationRelativeTo(null);
        reset();
    }

    private JButton createControlButton(String text) {
        JButton btn = new JButton(text);
        Dimension size = new Dimension(156, 42); // 统一宽高
        btn.setPreferredSize(size);
        btn.setMinimumSize(size);
        btn.setMaximumSize(size);
        btn.setFont(new Font("Microsoft YaHei", Font.BOLD, 14));
        btn.setForeground(new Color(60, 40, 20));
        btn.setBackground(new Color(255, 232, 188));
        btn.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(170, 120, 60), 2, true),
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

    // ================= Game control =================

    private void toggleMode() {
        if (gameMode == GameMode.PVE) gameMode = GameMode.PVP;
        else gameMode = GameMode.PVE;
        applyModeSettings();
        stopDemoIfRunning();
        reset();
    }

    private void applyModeSettings() {
        boolean isPve = (gameMode == GameMode.PVE);
        diffBox.setEnabled(isPve);
        demoBtn.setEnabled(isPve);
        modeBtn.setText(isPve ? "切换到 PVP" : "切换到 PVE");

        if (!isPve) {
            // 禁用 AI 状态显示
            aiTimerLabel.setText("AI: 已禁用");
            aiTimerLabel.setForeground(new Color(130, 130, 130));
            playerTimerLabel.setText("");
            messageLabel.setText("  ");
        } else {
            aiTimerLabel.setText("AI: 待机");
            aiTimerLabel.setForeground(new Color(30, 30, 30));
        }
    }

    private void reset() {
        for (int i = 0; i < SIZE; i++) Arrays.fill(board[i], EMPTY);
        moves.clear();
        gameOver = false;
        messageLabel.setText("  ");
        clearHeat(threatHeatHumanVsAI);
        clearHeat(threatHeatAI_Black);
        clearHeat(threatHeatAI_White);

        if (gameMode == GameMode.PVE) {
            playerTurn = humanAsBlack; // 玩家是否先手
            status.setText(playerTurn ? "落子：玩家(黑)" : "AI 先手中...");
            history.startStopwatch();
            boardPanel.repaint();
            if (playerTurn && !demoMode) startPlayerTimer();
            else if (!playerTurn && !demoMode) aiMove(); // AI 先手为白
            else if (demoMode) startAIDemoLoop();
        } else {
            // PVP
            currentColorPVP = startingColorPVP;
            status.setText(currentColorPVP == BLACK ? "轮到：黑方" : "轮到：白方");
            playerTimer.stop();
            history.startStopwatch();
            boardPanel.repaint();
        }
    }

    private void toggleFirst() {
        if (gameMode == GameMode.PVE) {
            humanAsBlack = !humanAsBlack;
            JOptionPane.showMessageDialog(this, humanAsBlack ? "玩家先手" : "电脑先手");
        } else {
            startingColorPVP = (startingColorPVP == BLACK ? WHITE : BLACK);
            JOptionPane.showMessageDialog(this, startingColorPVP == BLACK ? "黑方先手" : "白方先手");
        }
        reset();
    }

    // PVE：悔棋一步（玩家落子与 AI 回应成对撤销），PVP：仅撤一手
    private void undoOne() {
        if (moves.isEmpty()) return;

        if (gameMode == GameMode.PVP) {
            Point last = moves.remove(moves.size() - 1);
            board[last.x][last.y] = EMPTY;
            gameOver = false;
            // 轮换颜色
            currentColorPVP = (currentColorPVP == BLACK ? WHITE : BLACK);
            status.setText(currentColorPVP == BLACK ? "轮到：黑方" : "轮到：白方");
            boardPanel.repaint();
            return;
        }

        // PVE
        int count = Math.min(2, moves.size());
        while (count-- > 0) {
            Point p = moves.remove(moves.size() - 1);
            board[p.x][p.y] = EMPTY;
        }
        gameOver = false;
        playerTurn = true;
        status.setText("落子：玩家(黑)");
        messageLabel.setText("  ");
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
            gameOver = false;

            boolean isBlack = true;
            while (sc.hasNextInt()) {
                int x = sc.nextInt(), y = sc.nextInt();
                board[x][y] = isBlack ? BLACK : WHITE;
                moves.add(new Point(x, y));
                isBlack = !isBlack;
            }
            boardPanel.repaint();

            if (gameMode == GameMode.PVE) {
                playerTurn = true;
                status.setText("落子：玩家(黑)");
                messageLabel.setText("  ");
                startPlayerTimer();
            } else {
                currentColorPVP = (moves.size() % 2 == 0) ? startingColorPVP
                        : (startingColorPVP == BLACK ? WHITE : BLACK);
                status.setText(currentColorPVP == BLACK ? "轮到：黑方" : "轮到：白方");
            }
        } catch (Exception e) {
            JOptionPane.showMessageDialog(this, "读取失败: " + e.getMessage());
        }
    }

    // ================= Timers =================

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
        if (gameMode != GameMode.PVE) {
            playerTimer.stop();
            return;
        }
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
            status.setText("玩家超时，判负");
            messageLabel.setText("时间结束，玩家判负");
            messageLabel.setForeground(new Color(176, 32, 32));
            history.finishAndStore(copyBoard(), "AI(白)", difficulty);
            boardPanel.repaint();
            return;
        }
        double s = remain / 1000.0;
        playerTimerLabel.setText(String.format("玩家计时: %.1fs", s));
        playerTimerLabel.setForeground(s <= 5.0 ? Color.RED : new Color(30, 30, 30));
    }

    // ================= Human / AI =================

    // PVE：AI 走白
    private void aiMove() {
        if (gameMode != GameMode.PVE) return;

        new Thread(() -> {
            aiDeadlineNanos = System.nanoTime() + AI_TIME_SEC_ARR[difficulty] * 1_000_000_000L;
            aiTimerLabel.setText("AI: 思考中...");

            // 更新 AI 对玩家威胁的“记忆”
            updateThreatMemory(threatHeatHumanVsAI, BLACK);
            searchMaxColor = WHITE;
            evalThreatHeat = threatHeatHumanVsAI;

            long start = System.currentTimeMillis();

            Point move = computeAIMoveSmart(); // 合并后的 AI
            if (move == null) move = new Point(SIZE / 2, SIZE / 2);
            board[move.x][move.y] = WHITE;
            moves.add(move);
            boolean win = checkWin(move.x, move.y, WHITE);
            long used = System.currentTimeMillis() - start;

            SwingUtilities.invokeLater(() -> {
                aiTimerLabel.setText(String.format("AI: %.2f 秒", used / 1000.0));
                if (win) {
                    gameOver = true;
                    status.setText("电脑胜利");
                    history.finishAndStore(copyBoard(), "AI(白)", difficulty);
                } else {
                    playerTurn = true;
                    status.setText("落子：玩家(黑)");
                    if (!demoMode) startPlayerTimer();
                }
                boardPanel.repaint();
            });
        }, "AI-White").start();
    }

    // ================= Demo mode (AI vs AI) =================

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

        final AtomicBoolean blackTurn = new AtomicBoolean(true);
        history.startStopwatch();

        demoThread = new Thread(() -> {
            while (demoMode && !gameOver) {
                if (!demoMode) break;

                // 黑方
                if (blackTurn.get()) {
                    aiDeadlineNanos = System.nanoTime() + AI_TIME_SEC_ARR[difficulty] * 1_000_000_000L;
                    updateThreatMemory(threatHeatAI_Black, WHITE);
                    searchMaxColor = BLACK;
                    evalThreatHeat = threatHeatAI_Black;

                    Point bm = computeAIMoveSmartForColor(BLACK);
                    if (bm == null) bm = new Point(SIZE / 2, SIZE / 2);
                    board[bm.x][bm.y] = BLACK;
                    moves.add(bm);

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
                    sleepQuiet(320);
                    blackTurn.set(false);
                    continue;
                }

                // 白方
                aiDeadlineNanos = System.nanoTime() + AI_TIME_SEC_ARR[difficulty] * 1_000_000_000L;
                updateThreatMemory(threatHeatAI_White, BLACK);
                searchMaxColor = WHITE;
                evalThreatHeat = threatHeatAI_White;

                Point wm = computeAIMoveSmartForColor(WHITE);
                if (wm == null) wm = new Point(SIZE / 2, SIZE / 2);
                board[wm.x][wm.y] = WHITE;
                moves.add(wm);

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
                sleepQuiet(320);
                blackTurn.set(true);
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

    private void stopPlayerTimerSafe() { if (playerTimer != null && playerTimer.isRunning()) playerTimer.stop(); }

    private static void sleepQuiet(long ms) { try { Thread.sleep(ms); } catch (InterruptedException ignored) {} }

    // ================= Helpers & win check =================

    private boolean checkWin(int x, int y, int color) {
        int[][] d = {{1,0},{0,1},{1,1},{1,-1}};
        for (int[] v : d) if (1 + count(x,y,v[0],v[1],color) + count(x,y,-v[0],-v[1],color) >= 5) return true;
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

    // ================= Board panel =================

    private class BoardPanel extends JPanel {
        BoardPanel() {
            setBackground(new Color(238,197,120));
            addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) {
                    if (gameOver || demoMode) return;
                    Point p = posToCell(e.getX(), e.getY());
                    if (p == null || board[p.x][p.y] != EMPTY) return;

                    if (gameMode == GameMode.PVP) {
                        int color = currentColorPVP;
                        board[p.x][p.y] = color;
                        moves.add(p);
                        if (checkWin(p.x, p.y, color)) {
                            gameOver = true;
                            String winnerText = color == BLACK ? "黑方胜利" : "白方胜利";
                            status.setText(winnerText);
                            history.finishAndStore(copyBoard(), winnerText, difficulty);
                        } else {
                            currentColorPVP = (color == BLACK) ? WHITE : BLACK;
                            status.setText(currentColorPVP == BLACK ? "轮到：黑方" : "轮到：白方");
                        }
                        repaint();
                        return;
                    }

                    // PVE：玩家执黑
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

            // 自适应网格：尽量贴近 panel 边缘
            int w = getWidth(), h = getHeight();
            int usableW = Math.max(1, w - PADDING*2);
            int usableH = Math.max(1, h - PADDING*2);
            int cell = Math.min(usableW/(SIZE-1), usableH/(SIZE-1));
            int gridW = cell * (SIZE - 1);
            int gridH = cell * (SIZE - 1);
            int ox = (w - gridW) / 2; // 居中
            int oy = (h - gridH) / 2;

            g2.setColor(Color.DARK_GRAY);
            for (int i = 0; i < SIZE; i++) {
                int x = ox + i * cell;
                int y = oy + i * cell;
                g2.drawLine(ox, y, ox + gridW, y);
                g2.drawLine(x, oy, x, oy + gridH);
            }
            // 星位
            int[] stars = {3,7,11};
            for (int sx: stars) for (int sy: stars)
                g2.fillOval(ox + sx*cell - 3, oy + sy*cell - 3, 6, 6);

            // 棋子
            for (int i = 0; i < SIZE; i++)
                for (int j = 0; j < SIZE; j++) {
                    if (board[i][j] == EMPTY) continue;
                    int cx = ox + i * cell, cy = oy + j * cell;
                    int r = Math.max(6, Math.min(20, cell/2 - 2));
                    if (board[i][j] == BLACK) {
                        g2.setColor(Color.BLACK);
                        g2.fillOval(cx - r, cy - r, r*2, r*2);
                    } else {
                        g2.setColor(Color.WHITE);
                        g2.fillOval(cx - r, cy - r, r*2, r*2);
                        g2.setColor(Color.BLACK);
                        g2.drawOval(cx - r, cy - r, r*2, r*2);
                    }
                }

            // 高亮最后一手
            if (!moves.isEmpty()) {
                Point last = moves.get(moves.size() - 1);
                int cx = ox + last.x * cell, cy = oy + last.y * cell;
                int r = Math.max(6, Math.min(20, cell/2 - 2));
                g2.setColor(Color.RED);
                g2.drawRect(cx - r - 2, cy - r - 2, r*2 + 4, r*2 + 4);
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

            // 最近格点取整
            int xi = Math.round((mx - ox) / (float) cell);
            int yi = Math.round((my - oy) / (float) cell);
            if (xi < 0 || yi < 0 || xi >= SIZE || yi >= SIZE) return null;
            int cx = ox + xi*cell, cy = oy + yi*cell;
            if (Math.max(Math.abs(mx - cx), Math.abs(my - cy)) <= cell / 2) return new Point(xi, yi);
            return null;
        }
    }

    // ================= History system =================

    private static class HistoryEntry {
        final int[][] snapshot; final String winner; final int difficulty; final long durationMillis;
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
                JLabel empty = new JLabel("暂无对局记录");
                empty.setHorizontalAlignment(SwingConstants.CENTER);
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
            return d==0?"简单(防守)": d==1?"中等(平衡)": d==2?"困难(进攻)":"测试Beta(更深搜)";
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

    // ================= Threat Memory（来自 v3） =================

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

    // ================= AI：搜索与评估 =================

    private static int opponentOf(int color){ return color==BLACK? WHITE: BLACK; }

    // 关键威胁必选：把成五/冲四/挡杀等点加入候选
    private void appendCriticalMoves(List<Point> out) {
        boolean[][] seen = new boolean[SIZE][SIZE];
        for (Point p: out) seen[p.x][p.y] = true;

        List<Point> critical = new ArrayList<>();
        critical.addAll(listWinningThreatSquares(WHITE));
        critical.addAll(listWinningThreatSquares(BLACK));
        critical.addAll(listMakeFourSquares(WHITE));
        critical.addAll(listMakeFourSquares(BLACK));

        for (Point p : critical) {
            if (!seen[p.x][p.y]) { out.add(p); seen[p.x][p.y] = true; }
        }
    }

    private List<Point> listWinningThreatSquares(int color) {
        List<Point> res = new ArrayList<>();
        for (int x=0;x<SIZE;x++) for (int y=0;y<SIZE;y++) if (board[x][y]==EMPTY) {
            board[x][y]=color;
            if (checkWin(x,y,color)) res.add(new Point(x,y));
            board[x][y]=EMPTY;
        }
        return res;
    }

    private List<Point> listMakeFourSquares(int color) {
        List<Point> res = new ArrayList<>(); int[][] dirs={{1,0},{0,1},{1,1},{1,-1}};
        for (int x=0;x<SIZE;x++) for (int y=0;y<SIZE;y++) if (board[x][y]==EMPTY) {
            for (int[] d:dirs) {
                int c = 1 + countDir(x,y,d[0],d[1],color) + countDir(x,y,-d[0],-d[1],color);
                boolean o1 = openEnd(x,y,d[0],d[1]);
                boolean o2 = openEnd(x,y,-d[0],-d[1]);
                if (c==4 && (o1||o2)) { res.add(new Point(x,y)); break; }
            }
        }
        return res;
    }

    private boolean openEnd(int x,int y,int dx,int dy){
        int i=x+dx,j=y+dy;
        while(inBoard(i,j) && board[i][j]!=EMPTY){ i+=dx; j+=dy; }
        return inBoard(i,j);
    }

    // —— 走子二次排序（Killer + History + 中心 + 威胁热度） ——
    private void orderMoves(List<Point> cand, int ply) {
        final Point k1 = killerMoves[ply][0], k2 = killerMoves[ply][1];
        final double[][] heat = (evalThreatHeat != null) ? evalThreatHeat : new double[SIZE][SIZE];

        cand.sort((a,b)->{
            if (k1!=null && a.equals(k1)) return -1; if (k1!=null && b.equals(k1)) return 1;
            if (k2!=null && a.equals(k2)) return -1; if (k2!=null && b.equals(k2)) return 1;
            int ha = historyScore[a.x][a.y], hb = historyScore[b.x][b.y];
            if (ha!=hb) return Integer.compare(hb, ha);
            int ca = Math.abs(a.x-SIZE/2)+Math.abs(a.y-SIZE/2);
            int cb = Math.abs(b.x-SIZE/2)+Math.abs(b.y-SIZE/2);
            if (ca!=cb) return Integer.compare(ca, cb);
            return Double.compare(heat[b.x][b.y], heat[a.x][a.y]);
        });
    }

    // —— 迭代加深 + 愿望窗（白方为例，演示黑白复用） ——
    private static class SearchResult { final Point move; final int score; SearchResult(Point m,int s){move=m;score=s;} }

    private Point computeAIMoveSmart() {
        // 1) 即刻战术：自己赢/挡赢/双活三/造势
        Point win = findWinningMove(WHITE); if (win != null) return win;
        Point block = findWinningMove(BLACK); if (block != null) return block;
        Point dbl3 = findDoubleThreeCell(WHITE); if (dbl3 != null) return dbl3;
        Point pattern = findAggressivePatternMove(WHITE); if (pattern != null) return pattern;

        searchMaxColor = WHITE;
        evalThreatHeat = threatHeatHumanVsAI;

        // 清空 killer/history
        for (Point[] row : killerMoves) Arrays.fill(row, null);
        for (int i=0;i<SIZE;i++) Arrays.fill(historyScore[i], 0);

        int maxDepth = DEPTH[difficulty];
        Point best = null; int bestScore = Integer.MIN_VALUE;

        for (int d=1; d<=maxDepth; d++) {
            if (System.nanoTime() >= aiDeadlineNanos) break;

            int window = 500;
            int alpha = (lastRootScore!=null)? lastRootScore - window : Integer.MIN_VALUE/4;
            int beta  = (lastRootScore!=null)? lastRootScore + window : Integer.MAX_VALUE/4;

            SearchResult r = searchRootWHITE(d, best, alpha, beta);
            if (r == null) break;

            // 窗口失败则全窗重搜
            if (r.score <= alpha || r.score >= beta) {
                r = searchRootWHITE(d, best, Integer.MIN_VALUE/4, Integer.MAX_VALUE/4);
            }

            best = r.move; bestScore = r.score; lastRootScore = bestScore;
            if (bestScore >= 900_000) break;
        }
        if (best == null) {
            List<Point> cand = genCandidates();
            return cand.isEmpty()? new Point(SIZE/2,SIZE/2) : cand.get(0);
        }
        return best;
    }

    private SearchResult searchRootWHITE(int depth, Point pvMove, int alpha, int beta) {
        List<Point> cand = genCandidates();
        if (pvMove != null) { cand.removeIf(p -> p.equals(pvMove)); cand.add(0, pvMove); }
        orderMoves(cand, 0);

        int best = Integer.MIN_VALUE; Point bestM = null;
        for (Point p : cand) {
            if (System.nanoTime() >= aiDeadlineNanos) break;
            board[p.x][p.y] = WHITE;

            int sc = checkWin(p.x,p.y,WHITE)? Integer.MAX_VALUE/16
                    : alphabeta(depth-1, alpha, beta, false, 1);

            board[p.x][p.y] = EMPTY;

            if (sc > best) { best = sc; bestM = p; }
            if (best > alpha) alpha = best;
        }
        return (bestM==null)? null : new SearchResult(bestM, best);
    }

    // —— 演示模式用：任意颜色根搜索（逻辑同上，只换颜色） ——
    private Point computeAIMoveSmartForColor(int color) {
        int foe = opponentOf(color);
        Point win = findWinningMove(color); if (win != null) return win;
        Point block = findWinningMove(foe); if (block != null) return block;
        Point dbl3 = findDoubleThreeCell(color); if (dbl3 != null) return dbl3;
        Point pattern = findAggressivePatternMove(color); if (pattern != null) return pattern;

        searchMaxColor = color;

        for (Point[] row : killerMoves) Arrays.fill(row, null);
        for (int i=0;i<SIZE;i++) Arrays.fill(historyScore[i], 0);

        int maxDepth = DEPTH[difficulty];
        Point best = null; int bestScore = Integer.MIN_VALUE;

        for (int d=1; d<=maxDepth; d++) {
            if (System.nanoTime() >= aiDeadlineNanos) break;

            int window = 500;
            int alpha = (lastRootScore!=null)? lastRootScore - window : Integer.MIN_VALUE/4;
            int beta  = (lastRootScore!=null)? lastRootScore + window : Integer.MAX_VALUE/4;

            SearchResult r = searchRootCOLOR(d, color, best, alpha, beta);
            if (r == null) break;

            if (r.score <= alpha || r.score >= beta) {
                r = searchRootCOLOR(d, color, best, Integer.MIN_VALUE / 4, Integer.MAX_VALUE / 4);
            }

            best = r.move; bestScore = r.score; lastRootScore = bestScore;
            if (bestScore >= 900_000) break;
        }
        if (best == null) {
            List<Point> cand = genCandidates();
            return cand.isEmpty()? new Point(SIZE/2,SIZE/2) : cand.get(0);
        }
        return best;
    }

    // 小技巧：用具名参数的伪样式辅助可读性（编译器会忽略 label）
    private SearchResult searchRootCOLOR(int depth, int color, Point pvMove, int alpha, int beta) {
        List<Point> cand = genCandidates();
        if (pvMove != null) { cand.removeIf(p -> p.equals(pvMove)); cand.add(0, pvMove); }
        orderMoves(cand, 0);

        int foe = opponentOf(color);
        int best = Integer.MIN_VALUE; Point bestM = null;
        for (Point p : cand) {
            if (System.nanoTime() >= aiDeadlineNanos) break;
            board[p.x][p.y] = color;

            int sc = checkWin(p.x,p.y,color)? Integer.MAX_VALUE/16
                    : alphabeta(depth-1, alpha, beta, false, 1); // 下一层最小

            board[p.x][p.y] = EMPTY;

            if (sc > best) { best = sc; bestM = p; }
            if (best > alpha) alpha = best;
        }
        return (bestM==null)? null : new SearchResult(bestM, best);
    }

    // —— Alpha-Beta（带 ply；剪枝时记录 Killer/History；叶子用静止搜索） ——
    private int alphabeta(int depth, int alpha, int beta, boolean maxTurn, int ply) {
        if (System.nanoTime() >= aiDeadlineNanos) return evaluateDynamic();

        if (depth == 0) {
            // 简化静止搜索：只扩展战术相关走，限制层数 2
            int turnColor = maxTurn ? searchMaxColor : opponentOf(searchMaxColor);
            return quiescence(alpha, beta, ply, 2, turnColor);
        }

        List<Point> cand = genCandidates();
        if (cand.isEmpty()) return evaluateDynamic();
        orderMoves(cand, ply);

        int me  = searchMaxColor;
        int foe = opponentOf(me);

        if (maxTurn) {
            int val = Integer.MIN_VALUE/4;
            for (Point p : cand) {
                if (System.nanoTime() >= aiDeadlineNanos) break;
                board[p.x][p.y] = me;
                int sc = checkWin(p.x,p.y,me) ? Integer.MAX_VALUE/16
                        : alphabeta(depth-1, alpha, beta, false, ply+1);
                board[p.x][p.y] = EMPTY;

                if (sc > val) val = sc;
                if (val > alpha) {
                    alpha = val;
                    if (alpha >= beta) { noteKiller(ply, p); addHistory(p, depth); break; }
                }
            }
            return val;
        } else {
            int val = Integer.MAX_VALUE/4;
            for (Point p : cand) {
                if (System.nanoTime() >= aiDeadlineNanos) break;
                board[p.x][p.y] = foe;
                int sc = checkWin(p.x,p.y,foe) ? Integer.MIN_VALUE/16
                        : alphabeta(depth-1, alpha, beta, true, ply+1);
                board[p.x][p.y] = EMPTY;

                if (sc < val) val = sc;
                if (val < beta) {
                    beta = val;
                    if (alpha >= beta) { noteKiller(ply, p); addHistory(p, depth); break; }
                }
            }
            return val;
        }
    }

    private void noteKiller(int ply, Point mv) {
        if (mv == null) return;
        if (killerMoves[ply][0] == null || !killerMoves[ply][0].equals(mv)) {
            killerMoves[ply][1] = killerMoves[ply][0];
            killerMoves[ply][0] = new Point(mv.x, mv.y);
        }
    }
    private void addHistory(Point mv, int depth) { historyScore[mv.x][mv.y] += depth*depth; }

    // —— 静止搜索：只扩展战术噪音（成四/挡杀等） ——
    private int quiescence(int alpha, int beta, int ply, int qDepth, int turnColor) {
        int standPat = evaluateDynamic();
        if (standPat >= beta) return standPat;
        if (standPat > alpha) alpha = standPat;
        if (qDepth <= 0) return standPat;

        List<Point> tactical = genTacticalCandidates();
        orderMoves(tactical, ply);

        for (Point p : tactical) {
            if (System.nanoTime() >= aiDeadlineNanos) break;
            board[p.x][p.y] = turnColor;
            int score = checkWin(p.x,p.y, turnColor) ? Integer.MAX_VALUE/16
                    : -quiescence(-beta, -alpha, ply+1, qDepth-1, opponentOf(turnColor)); // 简单 negamax 反转
            board[p.x][p.y] = EMPTY;

            if (score >= beta) return score;
            if (score > alpha) alpha = score;
        }
        return alpha;
    }

    private List<Point> genTacticalCandidates() {
        List<Point> out = new ArrayList<>();
        appendCriticalMoves(out);
        return out;
    }

    // —— 评估（保留 v3/v4 的风格 + 威胁热度惩罚） ——
    private int evaluateDynamic() {
        int totalStones = moves.size();
        double phase = totalStones < 20 ? 0.5 : totalStones < 60 ? 1.0 : 1.5;
        int atk = evaluateFor(searchMaxColor, true);
        int def = evaluateFor(opponentOf(searchMaxColor), false);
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
        if (inBoard(x-dx,y-dy) && board[x-dx][y-dy]==color) return 0; // 只算段首
        int cnt=1; int i=x+dx,j=y+dy; while(inBoard(i,j)&&board[i][j]==color){cnt++; i+=dx; j+=dy;}
        boolean o1 = inBoard(i,j) && board[i][j]==EMPTY;
        int i2=x-dx,j2=y-dy; while(inBoard(i2,j2)&&board[i2][j2]==color){cnt++; i2-=dx; j2-=dy;}
        boolean o2 = inBoard(i2,j2) && board[i2][j2]==EMPTY;
        int open=(o1?1:0)+(o2?1:0);

        if (cnt>=5) return 1_000_000;
        if (cnt==4) return open==2 ? 150_000 : 18_000;                   // 活四 / 冲四
        if (cnt==3) return open==2 ? (offensive? 14_000 : 7_000) : 900;  // 活三 / 眠三
        if (cnt==2) return open==2 ? (offensive? 700 : 400) : 80;        // 活二
        if (cnt==1 && open==2) return offensive? 20 : 10;                // 星位潜力
        return 0;
    }

    private int countDir(int x,int y,int dx,int dy,int color){
        int c=0; int i=x+dx,j=y+dy;
        while(inBoard(i,j)&&board[i][j]==color){c++; i+=dx;j+=dy;}
        return c;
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
                boolean o1 = openEnd(x,y,d[0],d[1]);
                boolean o2 = openEnd(x,y,-d[0],-d[1]);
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

    // 候选生成：近邻 + 靠中心；末尾强制合并关键威胁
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

        appendCriticalMoves(out); // 关键点必选
        return out;
    }

    // ================= main =================
    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new GomokuGUIadvanced_v8().setVisible(true));
    }
}
