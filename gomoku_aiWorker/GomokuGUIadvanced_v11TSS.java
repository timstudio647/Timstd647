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

public class GomokuGUIadvanced_v11TSS extends JFrame {

    // ====== 常量 ======
    static final int SIZE = 15;      // 15x15
    static final int EMPTY = 0, BLACK = 1, WHITE = 2;

    // 右栏统一宽度
    static final int SIDE_W = 200;
    static final Dimension SIDE_BTN = new Dimension(SIDE_W, 42);

    // v3 的参数原样保留
    private int difficulty = 1; // 0 简单、1 中等、2 困难
    private final int[] ATTACK_W   = {80, 100, 150};
    private final int[] DEFENSE_W  = {130, 100, 80};
    private final int[] DEPTH      = {2, 3, 3};
    private final int[] CAND_RANGE = {2, 2, 3};
    private final int[] PLAYER_TIME_SEC = {Integer.MAX_VALUE, 20, 15};
    private final int AI_TIME_SEC = 20;

    // 模式
    private enum GameMode { PVE, PVP }
    private GameMode gameMode = GameMode.PVE;
    private boolean humanAsBlack = true;         // PVE：玩家是否执黑
    private int currentColor = BLACK;            // PVP：当前轮到谁

    // UI
    private BoardPanel boardPanel;
    private JLabel status, aiTimerLabel, playerTimerLabel;
    private JButton newBtn, undoBtn, saveBtn, loadBtn, switchBtn, demoBtn, historyBtn, modeBtn, betaBtn;
    private JComboBox<String> diffBox;

    // 状态
    private final int[][] board = new int[SIZE][SIZE];
    private final List<Point> moves = new ArrayList<>();
    private boolean playerTurn = true;   // PVE：是否轮到玩家
    private boolean gameOver = false;

    // 计时
    private javax.swing.Timer playerTimer;
    private long playerDeadlineMillis;

    // AI 时间预算
    private volatile long aiDeadlineNanos;

    // 中止标志（新对局/切换模式时打断后台 AI）
    private volatile boolean aiAbort = false;

    // 演示模式
    private volatile boolean demoMode = false;
    private Thread demoThread;

    // 历史
    private final HistoryManager history = new HistoryManager();

    // Threat Memory（v3）
    private final double[][] threatHeatHumanVsAI = new double[SIZE][SIZE];
    private final double[][] threatHeatAI_Black  = new double[SIZE][SIZE];
    private final double[][] threatHeatAI_White  = new double[SIZE][SIZE];
    private static final double THREAT_DECAY = 0.90;
    private static final double THREAT_BOOST = 1.00;
    private static final int    THREAT_PENALTY_UNIT = 100;

    // 搜索视角
    private int searchMaxColor = WHITE;
    private double[][] evalThreatHeat = null;

    // 渲染冻结（AI 思考时只画快照）
    private volatile boolean freezePaint = false;
    private int[][] paintSnapshot = null;

    // Beta 主线显示（默认 false；仅在开启且 aiThinking 时绘制）
    private volatile boolean showBetaOverlay = false;
    private volatile boolean aiThinking = false;
    private volatile List<Point> betaPV = Collections.emptyList(); // 最多 4 手演示

    // 无价值“死四延长”根层惩罚（本版直接跳过，不再仅降权）
    private static final int PENALTY_WORTHLESS_DEAD4 = 150_000;

    public GomokuGUIadvanced_v11TSS() {
        super("Gomoku — 五子棋 v11TSS");

        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setLayout(new BorderLayout());

        // 顶部条
        JPanel topBar = new JPanel(new FlowLayout(FlowLayout.CENTER, 24, 10));
        topBar.setBackground(new Color(255, 244, 210));
        topBar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, new Color(220, 190, 120)));
        playerTimerLabel = new JLabel("玩家计时: ∞");
        playerTimerLabel.setFont(new Font("Microsoft YaHei", Font.BOLD, 16));
        aiTimerLabel = new JLabel("AI: 待机");
        aiTimerLabel.setFont(new Font("Microsoft YaHei", Font.BOLD, 16));
        topBar.add(playerTimerLabel);
        topBar.add(aiTimerLabel);
        add(topBar, BorderLayout.NORTH);

        // 棋盘（放入 ScrollPane，支持小窗滚动/大窗贴边）
        boardPanel = new BoardPanel();
        boardPanel.setPreferredSize(new Dimension(900, 900)); // 给个较大默认值
        add(new JScrollPane(boardPanel,
                ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED), BorderLayout.CENTER);

        // 右栏
        JPanel right = new JPanel();
        right.setLayout(new BoxLayout(right, BoxLayout.Y_AXIS));
        right.setBackground(new Color(247, 206, 120));
        right.setBorder(BorderFactory.createEmptyBorder(16, 12, 16, 12));

        status = new JLabel("落子：玩家(黑)");
        asTitleLabel(status, right);

        modeBtn   = createControlButton("切换模式：PVE");
        newBtn    = createControlButton("新对局");
        undoBtn   = createControlButton("悔棋");
        saveBtn   = createControlButton("存盘");
        loadBtn   = createControlButton("读盘");
        switchBtn = createControlButton("切换先手");
        demoBtn   = createControlButton("演示模式");
        historyBtn= createControlButton("历史对局");
        betaBtn   = createControlButton("Beta off"); // 默认 Beta off

        right.add(Box.createVerticalStrut(4));
        right.add(modeBtn);
        right.add(Box.createVerticalStrut(8));
        right.add(newBtn);
        right.add(Box.createVerticalStrut(8));
        right.add(undoBtn);
        right.add(Box.createVerticalStrut(8));
        right.add(saveBtn);
        right.add(Box.createVerticalStrut(8));
        right.add(loadBtn);
        right.add(Box.createVerticalStrut(8));
        right.add(switchBtn);
        right.add(Box.createVerticalStrut(8));
        right.add(demoBtn);
        right.add(Box.createVerticalStrut(8));
        right.add(historyBtn);
        right.add(Box.createVerticalStrut(16));

        JLabel diffTitle = new JLabel("AI 难度(仅 PVE)");
        diffTitle.setAlignmentX(Component.LEFT_ALIGNMENT);
        diffTitle.setFont(new Font("Microsoft YaHei", Font.BOLD, 14));
        diffTitle.setForeground(new Color(70, 45, 20));
        diffBox = new JComboBox<>(new String[]{"简单(防守)", "中等(平衡)", "困难(进攻)"});
        diffBox.setSelectedIndex(difficulty);
        stylizeCombo(diffBox);
        right.add(diffTitle);
        right.add(Box.createVerticalStrut(6));
        right.add(diffBox);

        right.add(Box.createVerticalStrut(16));
        right.add(betaBtn);
        right.add(Box.createVerticalGlue());

        JScrollPane rightScroll = new JScrollPane(right,
                ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        rightScroll.setPreferredSize(new Dimension(SIDE_W + 36, 0));
        add(rightScroll, BorderLayout.EAST);

        // 事件（新对局/切换模式：即时）
        modeBtn.addActionListener(e -> toggleModeImmediate());
        newBtn.addActionListener(e -> startNewGameImmediate());
        undoBtn.addActionListener(e -> { if (!demoMode) undoOne(); });
        saveBtn.addActionListener(e -> saveGame());
        loadBtn.addActionListener(e -> { stopDemoIfRunning(); abortAIAndCleanup(); loadGame(); });
        switchBtn.addActionListener(e -> { stopDemoIfRunning(); abortAIAndCleanup(); toggleFirst(); });
        diffBox.addActionListener(e -> { difficulty = diffBox.getSelectedIndex(); updatePlayerTimerLabelForDifficulty(); });
        demoBtn.addActionListener(e -> {
            if (gameMode != GameMode.PVE) {
                JOptionPane.showMessageDialog(this, "演示模式仅 PVE 可用");
                return;
            }
            toggleDemoMode();
        });
        historyBtn.addActionListener(e -> new HistoryViewer(this, history).setVisible(true));
        betaBtn.addActionListener(e -> {
            if (gameMode != GameMode.PVE) return;
            showBetaOverlay = !showBetaOverlay;
            updateBetaButtonText();
            boardPanel.repaint();
        });

        // 计时器
        playerTimer = new javax.swing.Timer(100, e -> onPlayerTick());

        applyModeSettings();
        pack();
        setLocationRelativeTo(null);
        reset();
    }

    // ===== UI 工具 =====
    private void asTitleLabel(JLabel label, JPanel parent) {
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        label.setFont(new Font("Microsoft YaHei", Font.BOLD, 18));
        label.setForeground(new Color(70, 45, 20));
        label.setBorder(BorderFactory.createEmptyBorder(4, 4, 12, 4));
        parent.add(label);
    }
    private JButton createControlButton(String text) {
        JButton btn = new JButton(text);
        btn.setAlignmentX(Component.LEFT_ALIGNMENT);
        btn.setPreferredSize(SIDE_BTN);
        btn.setMaximumSize(SIDE_BTN);
        btn.setMinimumSize(SIDE_BTN);
        btn.setFocusPainted(false);
        btn.setBackground(new Color(255, 230, 180));
        btn.setForeground(new Color(70, 45, 20));
        btn.setFont(new Font("Microsoft YaHei", Font.BOLD, 14));
        btn.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(new Color(220, 180, 90), 1, true),
                BorderFactory.createEmptyBorder(8, 12, 8, 12)
        ));
        btn.addMouseListener(new MouseAdapter() {
            @Override public void mouseEntered(MouseEvent e) { btn.setBackground(new Color(255, 240, 200)); }
            @Override public void mouseExited(MouseEvent e)  { btn.setBackground(new Color(255, 230, 180)); }
            @Override public void mousePressed(MouseEvent e) { btn.setBackground(new Color(255, 220, 160)); }
            @Override public void mouseReleased(MouseEvent e){
                if (btn.contains(e.getPoint())) btn.setBackground(new Color(255, 240, 200));
                else btn.setBackground(new Color(255, 230, 180));
            }
        });
        return btn;
    }
    private void stylizeCombo(JComboBox<String> combo) {
        combo.setAlignmentX(Component.LEFT_ALIGNMENT);
        combo.setPreferredSize(SIDE_BTN);
        combo.setMaximumSize(SIDE_BTN);
        combo.setMinimumSize(SIDE_BTN);
        combo.setBackground(new Color(255, 239, 200));
        combo.setForeground(new Color(70, 45, 20));
        combo.setFont(new Font("Microsoft YaHei", Font.PLAIN, 14));
        combo.setFocusable(false);
        combo.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(new Color(220, 180, 90), 1, true),
                BorderFactory.createEmptyBorder(4, 8, 4, 8)
        ));
        combo.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    }
    private void updateBetaButtonText() {
        betaBtn.setText(showBetaOverlay ? "Beta on" : "Beta off");
    }

    // ===== 模式与对局控制 =====
    private void applyModeSettings() {
        boolean isPve = (gameMode == GameMode.PVE);
        diffBox.setEnabled(isPve);
        demoBtn.setEnabled(isPve);
        switchBtn.setEnabled(isPve);
        betaBtn.setEnabled(isPve);
        modeBtn.setText(isPve ? "切换模式：PVE" : "切换模式：PVP");
        updateBetaButtonText();
        updatePlayerTimerLabelForDifficulty();
    }

    // 新对局优先：立即清盘并保留当前设置（含 Demo/Beta/先手/难度）
    private void startNewGameImmediate() {
        boolean demoWasOn = demoMode;
        stopDemoIfRunning();
        demoMode = demoWasOn;
        abortAIAndCleanup();
        reset();
    }

    // 切换模式：未完局先入历史；PVE 初始化 Demo/Beta 关闭
    private void toggleModeImmediate() {
        if (!moves.isEmpty() && !gameOver) {
            history.finishAndStore(copyBoard(), "未完局-切换到" + (gameMode==GameMode.PVE?"PVP":"PVE"), difficulty);
        }
        stopDemoIfRunning();
        abortAIAndCleanup();

        gameMode = (gameMode == GameMode.PVE) ? GameMode.PVP : GameMode.PVE;

        if (gameMode == GameMode.PVE) { demoMode = false; showBetaOverlay = false; }
        else { demoMode = false; showBetaOverlay = false; }

        applyModeSettings();
        reset();
    }

    // 中止后台 AI 并清理渲染冻结
    private void abortAIAndCleanup() {
        aiAbort = true;
        try { Thread.sleep(50); } catch (InterruptedException ignored) {}
        aiAbort = false;
        freezePaint = false;
        paintSnapshot = null;
        aiThinking = false;
        betaPV = Collections.emptyList();
        boardPanel.repaint();
    }

    private void toggleFirst() {
        humanAsBlack = !humanAsBlack;
        JOptionPane.showMessageDialog(this, humanAsBlack ? "玩家先手(黑)" : "电脑先手(白)");
        reset();
    }

    private void reset() {
        for (int i = 0; i < SIZE; i++) Arrays.fill(board[i], EMPTY);
        moves.clear();
        gameOver = false;
        aiThinking = false;
        betaPV = Collections.emptyList();

        clearHeat(threatHeatHumanVsAI);
        clearHeat(threatHeatAI_Black);
        clearHeat(threatHeatAI_White);

        history.startStopwatch();

        if (gameMode == GameMode.PVE) {
            if (demoMode) {
                playerTimer.stop();
                status.setText("AI 对战中...");
                startAIDemoLoop();
                demoBtn.setText("暂停演示");
                playerTimerLabel.setText("玩家计时: ∞");
                aiTimerLabel.setText("AI: 演示中");
                boardPanel.repaint();
                return;
            }
            playerTurn = humanAsBlack;
            currentColor = BLACK;
            status.setText(playerTurn ? "落子：玩家(黑)" : "AI 先手中...");
            if (playerTurn) startPlayerTimer();
            else aiMove();
        } else {
            playerTimer.stop();
            currentColor = BLACK;
            status.setText("轮到：黑方");
            playerTimerLabel.setText("PVP：无计时");
            aiTimerLabel.setText("AI：已禁用");
            boardPanel.repaint();
        }
    }

    private void undoOne() {
        if (moves.isEmpty()) return;
        if (gameMode == GameMode.PVP) {
            Point last = moves.remove(moves.size() - 1);
            board[last.x][last.y] = EMPTY;
            gameOver = false;
            currentColor = (currentColor == BLACK) ? WHITE : BLACK;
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
        clearHeat(threatHeatHumanVsAI);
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
            clearHeat(threatHeatHumanVsAI);
            moves.clear();
            gameOver = false;
            if (gameMode == GameMode.PVE) playerTurn = true;
            boolean isBlack = true;
            while (sc.hasNextInt()) {
                int x = sc.nextInt(), y = sc.nextInt();
                board[x][y] = isBlack ? BLACK : WHITE;
                moves.add(new Point(x, y));
                isBlack = !isBlack;
            }
            if (gameMode == GameMode.PVE) {
                status.setText("落子：玩家(黑)");
                boardPanel.repaint();
                startPlayerTimer();
            } else {
                currentColor = (moves.size() % 2 == 0) ? BLACK : WHITE;
                status.setText(currentColor == BLACK ? "轮到：黑方" : "轮到：白方");
                boardPanel.repaint();
            }
        } catch (Exception e) {
            JOptionPane.showMessageDialog(this, "读取失败: " + e.getMessage());
        }
    }

    // ===== 计时 =====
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
            playerTimer.stop(); return;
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

    // ===== AI 调用 =====
    private void aiMove() {
        new Thread(() -> {
            freezePaint = true;
            paintSnapshot = copyBoard();
            SwingUtilities.invokeLater(boardPanel::repaint);

            aiDeadlineNanos = System.nanoTime() + AI_TIME_SEC * 1_000_000_000L;
            aiThinking = true;
            SwingUtilities.invokeLater(() -> aiTimerLabel.setText("AI: 思考中..."));

            // v3 前置：Threat Memory 更新 + 搜索视角
            updateThreatMemory(threatHeatHumanVsAI, BLACK);
            searchMaxColor = WHITE;
            evalThreatHeat = threatHeatHumanVsAI;

            long start = System.currentTimeMillis();

            // v3 核心 + v11TSS 防御优化 + TSS + 根层死四过滤 + 轻量 PV
            Point move = computeAIMoveSmart_WhiteRoot();
            if (move == null) move = new Point(SIZE / 2, SIZE / 2);

            // 若被“新对局/切换模式”中止，则直接退出
            if (aiAbort) {
                aiThinking = false;
                freezePaint = false;
                paintSnapshot = null;
                return;
            }

            board[move.x][move.y] = WHITE;
            moves.add(move);
            boolean win = checkWin(move.x, move.y, WHITE);
            long used = System.currentTimeMillis() - start;

            freezePaint = false;
            paintSnapshot = null;
            aiThinking = false;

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

    // ===== 演示模式（AI vs AI） =====
    private void toggleDemoMode() {
        demoMode = !demoMode;
        if (demoMode) {
            if (gameMode != GameMode.PVE) {
                JOptionPane.showMessageDialog(this, "演示模式仅 PVE 可用");
                demoMode = false; return;
            }
            if (playerTimer.isRunning()) playerTimer.stop();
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
            boolean blackTurn = true;
            history.startStopwatch();
            while (demoMode && !gameOver) {
                if (blackTurn) {
                    freezePaint = true; paintSnapshot = copyBoard();
                    aiDeadlineNanos = System.nanoTime() + AI_TIME_SEC * 1_000_000_000L;
                    updateThreatMemory(threatHeatAI_Black, WHITE);
                    searchMaxColor = BLACK; evalThreatHeat = threatHeatAI_Black;
                    Point bm = computeAIMoveSmartForColor(BLACK);
                    if (bm == null) bm = new Point(SIZE / 2, SIZE / 2);
                    board[bm.x][bm.y] = BLACK; moves.add(bm);
                    freezePaint = false; paintSnapshot = null;
                    if (checkWin(bm.x,bm.y,BLACK)) {
                        gameOver = true;
                        SwingUtilities.invokeLater(() -> {
                            status.setText("演示结束：黑胜");
                            history.finishAndStore(copyBoard(), "黑(AI)", difficulty);
                            boardPanel.repaint();
                        });
                    } else SwingUtilities.invokeLater(boardPanel::repaint);
                } else {
                    freezePaint = true; paintSnapshot = copyBoard();
                    aiDeadlineNanos = System.nanoTime() + AI_TIME_SEC * 1_000_000_000L;
                    updateThreatMemory(threatHeatAI_White, BLACK);
                    searchMaxColor = WHITE; evalThreatHeat = threatHeatAI_White;
                    Point wm = computeAIMoveSmartForColor(WHITE);
                    if (wm == null) wm = new Point(SIZE / 2, SIZE / 2);
                    board[wm.x][wm.y] = WHITE; moves.add(wm);
                    freezePaint = false; paintSnapshot = null;
                    if (checkWin(wm.x,wm.y,WHITE)) {
                        gameOver = true;
                        SwingUtilities.invokeLater(() -> {
                            status.setText("演示结束：白胜");
                            history.finishAndStore(copyBoard(), "白(AI)", difficulty);
                            boardPanel.repaint();
                        });
                    } else SwingUtilities.invokeLater(boardPanel::repaint);
                }
                blackTurn = !blackTurn;
                try { Thread.sleep(300); } catch (InterruptedException ignored) {}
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

    // ===== Threat Memory（v3） =====
    private void clearHeat(double[][] heat) {
        for (int i = 0; i < SIZE; i++) Arrays.fill(heat[i], 0.0);
    }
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

    // ===== v11TSS：核心搜索入口（白方） =====
    private static int opponentOf(int color){ return color==BLACK? WHITE: BLACK; }

    private Point computeAIMoveSmart_WhiteRoot() {
        // 1) 自己直接赢
        Point win = findWinningMove(WHITE);
        if (win != null) { betaPV = Arrays.asList(win); return win; }

        // 2) 挡对手直接赢
        Point block = findWinningMove(BLACK);
        if (block != null) { betaPV = Arrays.asList(block); return block; }

        // 3) 强制拦截对手“活三”
        Point blockL3 = tryBlockOpponentLiveThree(WHITE);
        if (blockL3 != null) { betaPV = Arrays.asList(blockL3); return blockL3; }
        
        if (!hasMyLiveThreeOrDeadFour(WHITE)) {
            Map<Point,Integer> mustBlocks = collectOpponentImmediateFourCells(BLACK);
            if (!mustBlocks.isEmpty()) {
                Point bestDef = pickBestLiveThreeBlocker(mustBlocks, WHITE);
                if (bestDef != null) { betaPV = Arrays.asList(bestDef); return bestDef; }
            }
        }

        // 4) 造势（冲四/活三的启发式）
        Point dbl3 = findDoubleThreeCell(WHITE);
        if (dbl3 != null) { betaPV = Arrays.asList(dbl3); return dbl3; }
        
        Point pattern = findAggressivePatternMove(WHITE);
        if (pattern != null) { betaPV = Arrays.asList(pattern); return pattern; }

        // 5) 轻量 TSS（威胁空间搜索）
        Point tssTry = tssPickMoveIfAny(WHITE);
        if (tssTry != null) { betaPV = Arrays.asList(tssTry); return tssTry; }

        // 6) 常规 αβ 搜索（根层禁止“无意义四延长”）
        int bestScore = Integer.MIN_VALUE;
        Point best = null;
        List<Point> cand = genCandidates();
        if (cand.isEmpty()) { betaPV = Collections.emptyList(); return new Point(SIZE/2, SIZE/2); }

        for (Point p : cand) {
            if (System.nanoTime() >= aiDeadlineNanos) break;

            // —— 必禁：无意义的“死三→死四”延长
            if (isWorthlessDeadFourExtension(p.x, p.y, WHITE)) continue;

            board[p.x][p.y] = WHITE;
            int sc = checkWin(p.x,p.y,WHITE) ? Integer.MAX_VALUE/16
                    : alphabetaIterative(DEPTH[difficulty], Integer.MIN_VALUE/4, Integer.MAX_VALUE/4, false);
            board[p.x][p.y] = EMPTY;

            if (sc > bestScore) { bestScore = sc; best = p; }
        }
        setBetaPV(buildLightweightPV(best, WHITE, 4));
        return (best != null) ? best : cand.get(new Random().nextInt(cand.size()));
    }

    // —— 任意颜色（演示/黑方 AI）
    private Point computeAIMoveSmartForColor(int color) {
        int foe = opponentOf(color);

        Point win = findWinningMove(color);
        if (win != null) return win;

        Point block = findWinningMove(foe);
        if (block != null) return block;

        // 强制拦截对手活三
        Point blockL3 = tryBlockOpponentLiveThree(color);
        if (blockL3 != null) return blockL3;
        
        if (!hasMyLiveThreeOrDeadFour(color)) {
            Map<Point,Integer> mustBlocks = collectOpponentImmediateFourCells(foe);
            if (!mustBlocks.isEmpty()) {
                Point bestDef = pickBestLiveThreeBlocker(mustBlocks, color);
                if (bestDef != null) return bestDef;
            }
        }

        Point dbl3 = findDoubleThreeCell(color);
        if (dbl3 != null) return dbl3;
        
        Point pattern = findAggressivePatternMove(color);
        if (pattern != null) return pattern;

        // 轻量 TSS
        Point tssTry = tssPickMoveIfAny(color);
        if (tssTry != null) return tssTry;

        int bestScore = Integer.MIN_VALUE;
        Point best = null;
        List<Point> cand = genCandidates();
        if (cand.isEmpty()) return new Point(SIZE/2, SIZE/2);

        for (Point p : cand) {
            if (System.nanoTime() >= aiDeadlineNanos) break;
            if (isWorthlessDeadFourExtension(p.x, p.y, color)) continue;

            board[p.x][p.y] = color;
            int sc = checkWin(p.x,p.y,color) ? Integer.MAX_VALUE/16
                    : alphabetaIterative(DEPTH[difficulty], Integer.MIN_VALUE/4, Integer.MAX_VALUE/4, false);
            board[p.x][p.y] = EMPTY;
            if (sc > bestScore) { bestScore = sc; best = p; }
        }
        return (best != null) ? best : cand.get(new Random().nextInt(cand.size()));
    }

    // ===== 轻量 PV（用于 Beta 显示） =====
    private List<Point> buildLightweightPV(Point root, int firstColor, int maxLen) {
        if (root == null) return Collections.emptyList();
        List<Point> pv = new ArrayList<>();
        pv.add(new Point(root));
        int color = opponentOf(firstColor);
        board[root.x][root.y] = firstColor;
        for (int k = 1; k < maxLen; k++) {
            Point m = greedyOne(color);
            if (m == null) break;
            pv.add(m);
            board[m.x][m.y] = color;
            if (checkWin(m.x,m.y,color)) break;
            color = opponentOf(color);
        }
        for (int i = pv.size()-1; i >= 0; i--) {
            Point q = pv.get(i);
            board[q.x][q.y] = EMPTY;
        }
        return pv;
    }
    private Point greedyOne(int color) {
        int foe = opponentOf(color);
        Point win = findWinningMove(color); if (win!=null) return win;
        Point block = findWinningMove(foe); if (block!=null) return block;
        Point dbl3 = findDoubleThreeCell(color); if (dbl3!=null) return dbl3;
        Point pat = findAggressivePatternMove(color); if (pat!=null) return pat;
        List<Point> c = genCandidates();
        if (c.isEmpty()) return null;
        return c.get(0);
    }

    // ===== αβ（保持 v3） =====
    private int alphabetaIterative(int depth, int alpha, int beta, boolean maxTurn) {
        if (System.nanoTime() >= aiDeadlineNanos || depth == 0) return evaluateDynamic();

        List<Point> cand = genCandidates();
        if (cand.isEmpty()) return evaluateDynamic();

        int me = searchMaxColor, foe = opponentOf(me);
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
        if (inBoard(x-dx,y-dy) && board[x-dx][y-dy]==color) return 0; // 只算段首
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

    // ===== 无意义“死三→死四”检测（根层禁止） =====
    private boolean isWorthlessDeadFourExtension(int x, int y, int color) {
        if (board[x][y] != EMPTY) return false;
        board[x][y] = color;
        if (createsValuableThreatAt(x,y,color)) { board[x][y]=EMPTY; return false; }

        int[][] dirs={{1,0},{0,1},{1,1},{1,-1}};
        boolean dead4=false;
        for (int[] d: dirs) {
            int a = countDirPlaced(x,y,d[0],d[1],color);
            int b = countDirPlaced(x,y,-d[0],-d[1],color);
            int cnt = 1+a+b;
            if (cnt==4) {
                int ex1x=x+(a+1)*d[0], ex1y=y+(a+1)*d[1];
                int ex2x=x-(b+1)*d[0], ex2y=y-(b+1)*d[1];
                boolean o1=inBoard(ex1x,ex1y)&&board[ex1x][ex1y]==EMPTY;
                boolean o2=inBoard(ex2x,ex2y)&&board[ex2x][ex2y]==EMPTY;
                if (!o1 && !o2) { dead4=true; break; }
            }
        }
        board[x][y] = EMPTY;
        return dead4;
    }
    private int countDirPlaced(int x,int y,int dx,int dy,int color){
        int c=0; for (int i=x+dx,j=y+dy; inBoard(i,j) && board[i][j]==color; i+=dx,j+=dy) c++; return c;
    }
    private boolean createsValuableThreatAt(int x,int y,int color){
        if (checkWin(x,y,color)) return true;
        int[][] dirs={{1,0},{0,1},{1,1},{1,-1}};
        for (int[] d: dirs){
            int a=countDirPlaced(x,y,d[0],d[1],color), b=countDirPlaced(x,y,-d[0],-d[1],color);
            int cnt=1+a+b;
            int ex1x=x+(a+1)*d[0], ex1y=y+(a+1)*d[1];
            int ex2x=x-(b+1)*d[0], ex2y=y-(b+1)*d[1];
            boolean o1=inBoard(ex1x,ex1y)&&board[ex1x][ex1y]==EMPTY;
            boolean o2=inBoard(ex2x,ex2y)&&board[ex2x][ex2y]==EMPTY;
            int open=(o1?1:0)+(o2?1:0);
            if (cnt==4 && open>=1) return true; // 活四/冲四
            if (cnt==3 && open==2) return true; // 活三
        }
        return false;
    }

    // ===== 防御优化 A：强制拦截对手“活三” =====
    private Point tryBlockOpponentLiveThree(int myColor){
        int foe = opponentOf(myColor);

        // 收集所有对手活三的两个端点
        List<Point> ends = collectOpponentLiveThreeEnds(foe);
        if (ends.isEmpty()) return null;

        // 统计每个端点出现次数（一次落子最好能堵住多条活三）
        Map<String,Integer> freq = new HashMap<>();
        Map<String,Point> ref = new HashMap<>();
        for (Point p: ends){
            String k = p.x+"#"+p.y;
            freq.put(k, freq.getOrDefault(k,0)+1);
            ref.put(k, p);
        }

        // 选择：优先频次高；其次该点是否能带来我方威胁（活三/冲四/活四）；最后距离中心更近
        Point best=null; int bestScore=Integer.MIN_VALUE;
        int cx=SIZE/2, cy=SIZE/2;
        for (Map.Entry<String,Integer> en: freq.entrySet()){
            Point p = ref.get(en.getKey());
            if (board[p.x][p.y] != EMPTY) continue;
            int s = en.getValue()*1000; // 多堵优先
            board[p.x][p.y] = myColor;
            if (createsValuableThreatAt(p.x,p.y,myColor)) s += 50; // 顺手造势加分
            board[p.x][p.y] = EMPTY;
            s -= (Math.abs(p.x-cx)+Math.abs(p.y-cy)); // 越靠近中心越好
            if (s > bestScore){ bestScore = s; best = p; }
        }
        return best;
    }

 // 统一抓取“对手一着可成四”的所有空位（含连续活三与跳活三），并按方向数加权
    private List<Point> collectOpponentLiveThreeEnds(int foe){
        List<Point> ends = new ArrayList<>();
        int[][] dirs={{1,0},{0,1},{1,1},{1,-1}};

        for (int x=0; x<SIZE; x++){
            for (int y=0; y<SIZE; y++){
                if (board[x][y] != EMPTY) continue;

                // 暂落对手子，判断此空位是否“一落成四”
                board[x][y] = foe;

                int dirHit = 0; // 统计在多少个方向上能形成“四”（>=1 即为当前对手的活三必应点）
                for (int[] d: dirs){
                    int a = countDirPlaced(x,y,d[0],d[1],foe);
                    int b = countDirPlaced(x,y,-d[0],-d[1],foe);
                    int cnt = 1 + a + b;

                    if (cnt == 4){ // 成四
                        int ex1x = x + (a+1)*d[0], ex1y = y + (a+1)*d[1];
                        int ex2x = x - (b+1)*d[0], ex2y = y - (b+1)*d[1];
                        boolean o1 = inBoard(ex1x,ex1y) && board[ex1x][ex1y] == EMPTY;
                        boolean o2 = inBoard(ex2x,ex2y) && board[ex2x][ex2y] == EMPTY;

                        // 开放端>=1：包含活四与冲四（都是强威胁）
                        if (o1 || o2) dirHit++;
                    }
                }

                // 撤回临时子
                board[x][y] = EMPTY;

                // 命中多少方向就添加多少次（频次加权，方便上层 freq 统计优先处理能“一点多堵”的落点）
                for (int k=0; k<dirHit; k++) {
                    ends.add(new Point(x, y));
                }
            }
        }
        return ends;
    }


    // ===== 通用工具 =====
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

    // ===== 棋盘面板（动态几何 + 冻结渲染 + Beta 叠加） =====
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
                        board[p.x][p.y] = color; moves.add(p);
                        if (checkWin(p.x,p.y,color)) {
                            gameOver = true;
                            status.setText(color==BLACK ? "黑方胜利" : "白方胜利");
                            history.finishAndStore(copyBoard(), color==BLACK ? "黑方(玩家)" : "白方(玩家)", difficulty);
                        } else {
                            currentColor = (color == BLACK) ? WHITE : BLACK;
                            status.setText(currentColor == BLACK ? "轮到：黑方" : "轮到：白方");
                        }
                        repaint(); return;
                    }

                    if (!playerTurn) return;
                    board[p.x][p.y] = BLACK; moves.add(p);
                    if (checkWin(p.x,p.y,BLACK)) {
                        gameOver = true;
                        status.setText("玩家胜利");
                        history.finishAndStore(copyBoard(), "玩家(黑)", difficulty);
                        repaint();
                        if (playerTimer.isRunning()) playerTimer.stop();
                        return;
                    }
                    playerTurn = false;
                    if (playerTimer.isRunning()) playerTimer.stop();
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
            int pad = Math.max(16, Math.min(w, h) / 40); // 自适应边距
            int cell = Math.max(10, Math.min((w - pad*2)/(SIZE-1), (h - pad*2)/(SIZE-1)));
            int startX = (w - cell*(SIZE-1)) / 2;
            int startY = (h - cell*(SIZE-1)) / 2;

            int[][] drawBoard = (freezePaint && paintSnapshot != null) ? paintSnapshot : board;

            g2.setColor(Color.DARK_GRAY);
            for (int i = 0; i < SIZE; i++) {
                int x = startX + i * cell;
                int y = startY + i * cell;
                g2.drawLine(startX, y, startX + cell*(SIZE-1), y);
                g2.drawLine(x, startY, x, startY + cell*(SIZE-1));
            }
            int[] stars = {3,7,11};
            for (int sx: stars) for (int sy: stars)
                g2.fillOval(startX + sx*cell - 3, startY + sy*cell - 3, 6, 6);

            int stoneR = Math.max(6, (int)(cell * 0.45));
            for (int i = 0; i < SIZE; i++)
                for (int j = 0; j < SIZE; j++) {
                    int v = drawBoard[i][j];
                    if (v == EMPTY) continue;
                    int cx = startX + i*cell, cy = startY + j*cell;
                    if (v == BLACK) {
                        g2.setColor(Color.BLACK);
                        g2.fillOval(cx - stoneR, cy - stoneR, stoneR*2, stoneR*2);
                    } else {
                        g2.setColor(Color.WHITE);
                        g2.fillOval(cx - stoneR, cy - stoneR, stoneR*2, stoneR*2);
                        g2.setColor(Color.BLACK);
                        g2.drawOval(cx - stoneR, cy - stoneR, stoneR*2, stoneR*2);
                    }
                }

            if (!moves.isEmpty()) {
                Point last = moves.get(moves.size()-1);
                int cx = startX + last.x * cell, cy = startY + last.y * cell;
                g2.setColor(Color.RED);
                g2.drawRect(cx - stoneR - 2, cy - stoneR - 2, stoneR*2 + 4, stoneR*2 + 4);
            }

            if (showBetaOverlay && aiThinking && betaPV != null && !betaPV.isEmpty()) {
                Stroke old = g2.getStroke();
                g2.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1f, new float[]{6,6}, 0));
                g2.setColor(new Color(0, 100, 255, 160));
                for (int i = 0; i < betaPV.size(); i++) {
                    Point p = betaPV.get(i);
                    int cx = startX + p.x*cell, cy = startY + p.y*cell;
                    g2.drawOval(cx - stoneR, cy - stoneR, stoneR*2, stoneR*2);
                    if (i+1 < betaPV.size()) {
                        Point q = betaPV.get(i+1);
                        int nx = startX + q.x*cell, ny = startY + q.y*cell;
                        g2.drawLine(cx, cy, nx, ny);
                    }
                }
                g2.setStroke(old);
            }
        }

        private Point posToCell(int mx, int my) {
            int w = getWidth(), h = getHeight();
            int pad = Math.max(16, Math.min(w, h) / 40);
            int cell = Math.max(10, Math.min((w - pad*2)/(SIZE-1), (h - pad*2)/(SIZE-1)));
            int startX = (w - cell*(SIZE-1)) / 2;
            int startY = (h - cell*(SIZE-1)) / 2;

            int xi = Math.round((mx - startX) / (float) cell);
            int yi = Math.round((my - startY) / (float) cell);
            if (xi < 0 || yi < 0 || xi >= SIZE || yi >= SIZE) return null;
            int cx = startX + xi*cell, cy = startY + yi*cell;
            if (Math.max(Math.abs(mx - cx), Math.abs(my - cy)) <= cell / 2) return new Point(xi, yi);
            return null;
        }
    }

    // ===== 历史 =====
    private static class HistoryEntry {
        final int[][] snapshot; final String winner; final int difficulty; final long durationMillis;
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

            JPanel listPanel = new JPanel(new GridLayout(0,2,8,8));
            int start = Math.max(0, history.all().size()-10);
            for (int i = history.all().size()-1; i >= start; i--) {
                HistoryEntry e = history.all().get(i);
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

            JButton close = new JButton("关闭");
            close.addActionListener(ev -> dispose());
            JPanel south = new JPanel(new FlowLayout(FlowLayout.RIGHT));
            south.add(close);
            add(south, BorderLayout.SOUTH);

            setSize(800, 600);
            setLocationRelativeTo(owner);
        }
        private static String diffName(int d){ return d==0?"简单(防守)": d==1?"中等(平衡)":"困难(进攻)"; }
        private static class BoardSnapshotPanel extends JPanel {
            final int[][] snap;
            BoardSnapshotPanel(int[][] snap) { this.snap = snap; setPreferredSize(new Dimension(240, 240)); }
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

    // ===================== 轻量 TSS 模块（所有难度启用） =====================
    private static final class TssParams {
        final int maxPly;         // 证明深度
        final int nodeBudget;     // 节点预算
        final int maxReplies;     // 防守方最多尝试的必应点数
        final int maxForcingMoves;// 每层最多考虑的“强迫手”
        TssParams(int p, int b, int r, int m){ maxPly=p; nodeBudget=b; maxReplies=r; maxForcingMoves=m; }
    }
    private int tssNodeUsed = 0;

    private TssParams tssParamsForDifficulty() {
        switch (difficulty) {
            case 0: return new TssParams(1, 1500, 1, 6);   // 简单：极轻
            case 1: return new TssParams(2, 4000, 2, 10);  // 中等：适中
            default:return new TssParams(6, 8000, 3, 16);  // 困难：较深
        }
    }

    /** 根层入口：若找到“强迫手”则返回；否则 null。 */
    private Point tssPickMoveIfAny(int color){
        if (System.nanoTime() >= aiDeadlineNanos) return null;
        TssParams P = tssParamsForDifficulty();
        tssNodeUsed = 0;

        List<ThreatMove> forcing = enumerateForcingMoves(color, P.maxForcingMoves);
        for (ThreatMove tm : forcing) {
            if (System.nanoTime() >= aiDeadlineNanos) break;
            if (aiAbort) break;
            if (P.maxPly <= 1) return tm.move; // 1 层：直接用

            board[tm.move.x][tm.move.y] = color;
            boolean ok = tssDfs(color, 1, P, tm.replies);
            board[tm.move.x][tm.move.y] = EMPTY;
            if (ok) return tm.move;
        }
        return null;
    }

    private static final class ThreatMove {
        final Point move;
        final List<Point> replies;
        ThreatMove(Point m, List<Point> r){ move=m; replies=r; }
    }

    /** 扫描“强迫手”：落子后能形成 活四/冲四 或 双活三。 */
    private List<ThreatMove> enumerateForcingMoves(int color, int cap){
        List<ThreatMove> out = new ArrayList<>();
        List<Point> cand = genCandidates();
        int limitScan = Math.min(cand.size(), Math.max(cap*2, cap));
        for (int i=0;i<limitScan;i++){
            Point p = cand.get(i);
            if (board[p.x][p.y] != EMPTY) continue;
            if (isWorthlessDeadFourExtension(p.x, p.y, color)) continue; // 避免“无意义四”

            board[p.x][p.y] = color;

            if (checkWin(p.x,p.y,color)) {
                out.add(new ThreatMove(new Point(p), Collections.emptyList()));
                board[p.x][p.y] = EMPTY;
                break;
            }

            ThreatInfo ti = analyzeThreatCreatedAt(p.x, p.y, color);
            if (ti.isForcing()){
                out.add(new ThreatMove(new Point(p), ti.forcedReplies()));
            }

            board[p.x][p.y] = EMPTY;
            if (out.size() >= cap) break;
        }
        return out;
    }

    private static final class ThreatInfo {
        int fourEnds = 0;                // 新成“四”的开放端总数
        final List<Point> fourReply = new ArrayList<>();
        int liveThreeCount = 0;          // 新成“活三”的条数
        final List<Point> liveThreeEnds = new ArrayList<>();

        boolean isForcing(){ return fourEnds>=1 || liveThreeCount>=2; }

        List<Point> forcedReplies(){
            LinkedHashSet<String> seen = new LinkedHashSet<>();
            List<Point> R = new ArrayList<>();
            for(Point q : fourReply){ addUnique(R, seen, q); }
            if (fourEnds==0 && liveThreeCount>=2){
                for(Point q : liveThreeEnds){ addUnique(R, seen, q); }
            }
            return R;
        }
        private static void addUnique(List<Point> list, Set<String> seen, Point p){
            String k = p.x+"#"+p.y;
            if (!seen.contains(k)){ seen.add(k); list.add(new Point(p)); }
        }
    }

    private ThreatInfo analyzeThreatCreatedAt(int x, int y, int color){
        ThreatInfo ti = new ThreatInfo();
        int[][] dirs = {{1,0},{0,1},{1,1},{1,-1}};
        for (int[] d: dirs){
            int a=countDirPlaced(x,y,d[0],d[1],color), b=countDirPlaced(x,y,-d[0],-d[1],color);
            int cnt = 1+a+b;

            int ex1x=x+(a+1)*d[0], ex1y=y+(a+1)*d[1];
            int ex2x=x-(b+1)*d[0], ex2y=y-(b+1)*d[1];
            boolean o1=inBoard(ex1x,ex1y)&&board[ex1x][ex1y]==EMPTY;
            boolean o2=inBoard(ex2x,ex2y)&&board[ex2x][ex2y]==EMPTY;

            if (cnt==4){
                int open = (o1?1:0) + (o2?1:0);
                if (open >= 1){
                    ti.fourEnds += open;
                    if (o1) ti.fourReply.add(new Point(ex1x,ex1y));
                    if (o2) ti.fourReply.add(new Point(ex2x,ex2y));
                }
            } else if (cnt==3 && o1 && o2){
                ti.liveThreeCount++;
                ti.liveThreeEnds.add(new Point(ex1x,ex1y));
                ti.liveThreeEnds.add(new Point(ex2x,ex2y));
            }
        }
        return ti;
    }
    
 // ============= Live-3 Gate Utilities (v11TSS 强化防守) =============

 // 统计：若在 (x,y) 落 color，此时棋形在多少个方向上出现 “四连且至少一端空”（活四/冲四）
 private int countImmediateFourDirsAfterPlacing(int x, int y, int color) {
     if (!inBoard(x,y) || board[x][y] != EMPTY) return 0;
     board[x][y] = color;
     int dirsHit = 0;
     int[][] dirs = {{1,0},{0,1},{1,1},{1,-1}};
     for (int[] d : dirs) {
         int a = countDirPlaced(x, y, d[0], d[1], color);
         int b = countDirPlaced(x, y, -d[0], -d[1], color);
         int cnt = 1 + a + b;
         int ex1x = x + (a+1)*d[0], ex1y = y + (a+1)*d[1];
         int ex2x = x - (b+1)*d[0], ex2y = y - (b+1)*d[1];
         boolean o1 = inBoard(ex1x,ex1y) && board[ex1x][ex1y] == EMPTY;
         boolean o2 = inBoard(ex2x,ex2y) && board[ex2x][ex2y] == EMPTY;
         if (cnt == 4 && (o1 || o2)) dirsHit++;
     }
     board[x][y] = EMPTY;
     return dirsHit;
 }

 // 我方是否“本回合能做出活三或死四”（活三含连续与跳活三；死四指两端封死的四）
 private boolean hasMyLiveThreeOrDeadFour(int color) {
     // 候选只看邻近空位，避免全盘爆搜（与现有 genCandidates() 一致）
     List<Point> cand = genCandidates();
     if (cand.isEmpty()) cand = Collections.singletonList(new Point(SIZE/2, SIZE/2));

     for (Point p : cand) {
         if (board[p.x][p.y] != EMPTY) continue;
         board[p.x][p.y] = color;

         // 1) 死四：cnt==4 且两端都不空
         boolean dead4 = false;
         // 2) 连续活三：cnt==3 且两端都空
         boolean live3 = false;

         int[][] dirs = {{1,0},{0,1},{1,1},{1,-1}};
         for (int[] d : dirs) {
             int a = countDirPlaced(p.x, p.y, d[0], d[1], color);
             int b = countDirPlaced(p.x, p.y, -d[0], -d[1], color);
             int cnt = 1 + a + b;

             int ex1x = p.x + (a+1)*d[0], ex1y = p.y + (a+1)*d[1];
             int ex2x = p.x - (b+1)*d[0], ex2y = p.y - (b+1)*d[1];
             boolean o1 = inBoard(ex1x,ex1y) && board[ex1x][ex1y] == EMPTY;
             boolean o2 = inBoard(ex2x,ex2y) && board[ex2x][ex2y] == EMPTY;
             int open = (o1?1:0) + (o2?1:0);

             if (cnt == 4 && open == 0) dead4 = true;
             if (cnt == 3 && open == 2) live3 = true;
             if (dead4 || live3) break;
         }
         // 3) 跳活三：放下 p 后，只要再有任意空位 q 使得“下一手成四”(活四/冲四)，则视为跳活三
         boolean jump3 = false;
         if (!live3 && !dead4) {
             // 这里也用邻近候选即可
             List<Point> cand2 = genCandidates();
             for (Point q : cand2) {
                 if (q.x == p.x && q.y == p.y) continue;
                 if (board[q.x][q.y] != EMPTY) continue;
                 int dirsHit = countImmediateFourDirsAfterPlacing(q.x, q.y, color);
                 if (dirsHit > 0) { jump3 = true; break; }
             }
         }

         board[p.x][p.y] = EMPTY;
         if (dead4 || live3 || jump3) return true;
     }
     return false;
 }

 // 收集“对手下在该点会一着成四(活四/冲四)”的所有空位（覆盖连续活三 & 跳活三）
 // 返回：点 -> 命中的方向条数（用于多堵加权）
 private Map<Point, Integer> collectOpponentImmediateFourCells(int opponentColor) {
     Map<Point, Integer> map = new HashMap<>();
     // 只遍历邻近空位
     List<Point> cand = genCandidates();
     if (cand.isEmpty()) cand = Collections.singletonList(new Point(SIZE/2, SIZE/2));

     for (Point e : cand) {
         if (board[e.x][e.y] != EMPTY) continue;
         int dirsHit = countImmediateFourDirsAfterPlacing(e.x, e.y, opponentColor);
         if (dirsHit > 0) {
             map.merge(new Point(e.x, e.y), dirsHit, Integer::sum);
         }
     }
     return map;
 }

 // 评估：我方落在 c 后，对手“必应点”减少了多少（多堵），以及我方是否顺手造势
 private int scoreDefenceMoveWithSynergy(Point c, int myColor) {
     int foe = (myColor == BLACK ? WHITE : BLACK);

     // 原始对手威胁数（多少“下一手成四”的必应点）
     Map<Point,Integer> before = collectOpponentImmediateFourCells(foe);
     int beforeCount = before.size();

     // 模拟我方在 c 落子
     board[c.x][c.y] = myColor;

     // 堵完后的对手威胁数
     Map<Point,Integer> after = collectOpponentImmediateFourCells(foe);
     int afterCount = after.size();

     // 我方顺手造势：一着可四的方向数、是否出现活三/跳活三
     int myImmediateFours = 0;
     int[][] dirs = {{1,0},{0,1},{1,1},{1,-1}};
     for (int[] d : dirs) {
         // 检索“以 c 为端口的一着可四”很容易漏；这里简单地在邻近空位 q 上数一遍
         List<Point> candQ = genCandidates();
         for (Point q : candQ) {
             if (board[q.x][q.y] != EMPTY) continue;
             myImmediateFours += countImmediateFourDirsAfterPlacing(q.x, q.y, myColor);
         }
         break; // 只做一次 candQ 循环即可
     }
     boolean myLive3OrJump3 = hasMyLiveThreeOrDeadFour(myColor); // 这里包含活三/跳三/死四，取其“出现与否”

     board[c.x][c.y] = EMPTY;

     int reduce = Math.max(0, beforeCount - afterCount);
     int centerDist = Math.abs(c.x - SIZE/2) + Math.abs(c.y - SIZE/2);

     // 线性评分：多堵优先，其次顺手造势，再次中心微偏好
     int score = 200 * reduce
               +  80 * myImmediateFours
               +  60 * (myLive3OrJump3 ? 1 : 0)
               -  10 * centerDist;
     return score;
 }

 // 在“对手活三必应点”中选择最优的防守点：多堵 + 造势
 private Point pickBestLiveThreeBlocker(Map<Point,Integer> blockers, int myColor) {
     Point best = null;
     int bestScore = Integer.MIN_VALUE;
     for (Map.Entry<Point,Integer> e : blockers.entrySet()) {
         Point c = e.getKey();
         // 多堵频次作为基线加权
         int base = 60 * Math.max(1, e.getValue());
         int sc = base + scoreDefenceMoveWithSynergy(c, myColor);
         if (sc > bestScore) { bestScore = sc; best = c; }
     }
     return best;
 }


    /** 轻量 AND-OR 搜索：进攻方必须连续打出“强迫手”；防守方只试“必应点”。 */
    private boolean tssDfs(int atkColor, int ply, TssParams P, List<Point> defenderForcedReplies){
        if (System.nanoTime() >= aiDeadlineNanos) return false;
        if (aiAbort) return false;
        if (tssNodeUsed++ > P.nodeBudget) return false;

        int defColor = opponentOf(atkColor);

        // 防守层：若无必应点，则说明上一手是“无解威胁”→成功
        if (defenderForcedReplies == null || defenderForcedReplies.isEmpty()){
            return true;
        }
        int tries = Math.min(P.maxReplies, defenderForcedReplies.size());
        for (int i=0; i<tries; i++){
            Point d = defenderForcedReplies.get(i);
            if (board[d.x][d.y] != EMPTY) continue;
            board[d.x][d.y] = defColor;

            boolean ok;
            if (ply >= P.maxPly){
                ok = false; // 达到上限不再证明
            } else {
                ok = false;
                List<ThreatMove> forcing = enumerateForcingMoves(atkColor, P.maxForcingMoves);
                for (ThreatMove tm : forcing){
                    board[tm.move.x][tm.move.y] = atkColor;
                    boolean winNow = checkWin(tm.move.x, tm.move.y, atkColor);
                    if (winNow) ok = true;
                    else ok = tssDfs(atkColor, ply+1, P, tm.replies);
                    board[tm.move.x][tm.move.y] = EMPTY;
                    if (ok) break;
                }
            }
            board[d.x][d.y] = EMPTY;
            if (!ok) return false; // 对手找到一条能防住的路 → 链不成立
        }
        return true; // 所有必应都防不住 → 链成立
    }
    
    private void setBetaPV(List<Point> pv) {
        // 写一次性替换，volatile List<Point> 足够保证可见性
        betaPV = (pv == null) ? Collections.emptyList() : pv;
        // 仅在开启 Beta 且 AI 正在思考时才重绘（避免无意义刷新）
        if (showBetaOverlay && aiThinking && boardPanel != null) {
            SwingUtilities.invokeLater(boardPanel::repaint);
        }
    }
    
 // —— 将两侧都算：我方与对手的“线端外扩”和“跳位锚点”
    private void addLineExtensions(Set<Point> acc, int color) {
        int[][] dirs = {{1,0},{0,1},{1,1},{1,-1}};
        for (int x=0;x<SIZE;x++) for (int y=0;y<SIZE;y++) if (board[x][y]==color){
            for (int[] d: dirs){
                // 连子正向末端的外扩 1~2 步
                int a = countDirPlaced(x,y,d[0],d[1],color);
                int ex1x = x + (a+1)*d[0], ex1y = y + (a+1)*d[1];
                int ex2x = x + (a+2)*d[0], ex2y = y + (a+2)*d[1];
                if (inBoard(ex1x,ex1y) && board[ex1x][ex1y]==EMPTY) acc.add(new Point(ex1x,ex1y));
                if (inBoard(ex2x,ex2y) && board[ex2x][ex2y]==EMPTY) acc.add(new Point(ex2x,ex2y));

                // 反向末端
                int b = countDirPlaced(x,y,-d[0],-d[1],color);
                int ex3x = x - (b+1)*d[0], ex3y = y - (b+1)*d[1];
                int ex4x = x - (b+2)*d[0], ex4y = y - (b+2)*d[1];
                if (inBoard(ex3x,ex3y) && board[ex3x][ex3y]==EMPTY) acc.add(new Point(ex3x,ex3y));
                if (inBoard(ex4x,ex4y) && board[ex4x][ex4y]==EMPTY) acc.add(new Point(ex4x,ex4y));

                // 跳位锚点：在己子-空-己子的“跳三”型两端的口
                int jx1 = x + d[0], jy1 = y + d[1];
                int jx2 = x + 2*d[0], jy2 = y + 2*d[1];
                if (inBoard(jx2,jy2) && board[jx1][jy1]==EMPTY && board[jx2][jy2]==color) {
                    int lx = x - d[0], ly = y - d[1];
                    int rx = jx2 + d[0], ry = jy2 + d[1];
                    if (inBoard(lx,ly) && board[lx][ly]==EMPTY) acc.add(new Point(lx,ly));
                    if (inBoard(rx,ry) && board[rx][ry]==EMPTY) acc.add(new Point(rx,ry));
                }
            }
        }
    }

    // 进攻优先级（只用于候选排序，不改变最终评分）：更看重四/三/跳三和“二段合体”潜力
    private int offensivePriority(Point p, int myColor){
        if (board[p.x][p.y]!=EMPTY) return Integer.MIN_VALUE/4;
        board[p.x][p.y] = myColor;

        ThreatInfo ti = analyzeThreatCreatedAt(p.x,p.y,myColor);
        int immFour = ti.fourEnds;                             // 成四开放端数
        int live3   = ti.liveThreeCount;

        // 二段合体：下一手里我能在多少方向“一着可四”
        int forkish = 0;
        List<Point> nb = genCandidates();  // 只在邻近上近似统计即可
        for (int k=0; k<Math.min(12, nb.size()); k++){
            Point q = nb.get(k);
            if (board[q.x][q.y]==EMPTY) forkish += countImmediateFourDirsAfterPlacing(q.x,q.y,myColor);
        }

        board[p.x][p.y] = EMPTY;
        int center = Math.abs(p.x - SIZE/2) + Math.abs(p.y - SIZE/2);

        return  3000 * (immFour>0 ? 1:0)
              + 1200 * (live3>=2 ? 1:0)
              +  700 * (live3==1 ? 1:0)
              +  160 * forkish
              -   10 * center;
    }



    // ===== main =====
    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new GomokuGUIadvanced_v11TSS().setVisible(true));
    }
}
