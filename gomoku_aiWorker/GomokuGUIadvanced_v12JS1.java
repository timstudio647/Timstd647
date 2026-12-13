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

/**
 * v12（GUI/功能） + JS 引擎（ai-worker.js 语义转译）
 * - 顶层应用类名：v12JS
 * - 保留 v12 的所有 UI/模式/计时/历史/Beta 叠加/Threat Memory/TSS/防守闸门等
 * - 第 6 步搜索改为 JS 引擎（negamax + PVS + 字符串置换缓存 + 窗口滑动评分）
 * - Beta 叠加实时更新：引擎内部通过回调 setBetaPV
 */
public class GomokuGUIadvanced_v12JS1 extends JFrame {

    // ====== 常量 ======
    static final int SIZE = 15;      // 15x15
    static final int EMPTY = 0, BLACK = 1, WHITE = 2;

    // 右栏统一宽度
    static final int SIDE_W = 200;
    static final Dimension SIDE_BTN = new Dimension(SIDE_W, 42);

    // v3 的参数原样保留（评估等仍用于威胁热度/造势启发等）
    private int difficulty = 1; // 0 简单、1 中等、2 困难
    private final int[] ATTACK_W   = {80, 100, 150};
    private final int[] DEFENSE_W  = {130, 100, 80};
    private final int[] DEPTH      = {2, 3, 3};      // 仍用于旧 αβ（本版未用，但保留）
    private final int[] CAND_RANGE = {2, 2, 3};
    private final int[] PLAYER_TIME_SEC = {Integer.MAX_VALUE, 20, 15};
    private final int AI_TIME_SEC = 20;
    
 // 进攻-防守比较的阈值（>0 更偏进攻；<0 更偏防守）
    private static final int[] L3_ATTACK_BIAS = { -200_000, 0, +200_000 }; // 简单/中等/困难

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
    
 // —— 活二升级（VC2）权重（与现有评分量级对齐：单活三≈90万；这里是“下一手可达”的潜力，量级应更小）
    private static final int U2_NEXT_L3   = 9_000;   // 本手后，下一手可做出“活三”每处加分
    private static final int U2_NEXT_FOUR = 20_000;  // 本手后，下一手可做出“冲四/活四”每处加分
    private static final int U2_CENTER_PEN = 30;     // 距离中心的轻微折扣（越靠边，潜力越差）
    private static final int U2_SCAN_NEI   = 2;      // 扫描半径（只看本手附近 r<=2 的空点，快且足够）
    private static final int U2_SCAN_CAP   = 12;     // 最多检查的邻近空点数量（限时用）
    
 // === 轮转护栏：统一走子提交入口，防止并发导致的同色连走/脏提交 ===
    private final Object turnLock = new Object();  // 原子提交落子用
    private volatile int turnStamp = 0;            // 每次成功入盘 +1；AI 线程带着快照提交时做“版本校验”
    
 // 方向向量
    static final int[][] DIRS = {{0,1},{1,0},{1,1},{1,-1}};
    
    private static final int PAT_OPEN_THREE = 1 << 2;
    private static final int PAT_OPEN_FOUR  = 1 << 3;

    // 搜索视角（用于旧评估；JS 引擎不依赖此项，但保留）
    private int searchMaxColor = WHITE;
    private double[][] evalThreatHeat = null;

    // 渲染冻结（AI 思考时只画快照）
    private volatile boolean freezePaint = false;
    private int[][] paintSnapshot = null;
    
    // 开局指引（常态下保持关闭）
    private volatile boolean tinyGuide = true;

    // Beta 主线显示（默认 false；仅在开启且 aiThinking 时绘制）
    private volatile boolean showBetaOverlay = false;
    private volatile boolean aiThinking = false;
    private volatile List<Point> betaPV = Collections.emptyList(); // 最多若干手演示
    
 // ===== 引擎模式 =====
    private enum EngineMode { MIXED_V12, ONLY_JS, V3_COMPAT }
    private EngineMode engineMode = EngineMode.MIXED_V12;

    // UI：引擎模式下拉框
    private JComboBox<String> engineBox;

    
 // 节流：最近一次把 betaPV 送去重绘的时间（纳秒）
    private volatile long lastBetaUpdateNs = 0L;

    // ====== JS 引擎（整合）======
    private final JsCore jsCore = new JsCore(pv -> setBetaPVLive(pv));

    public GomokuGUIadvanced_v12JS1() {
        super("Gomoku — 五子棋 v12.1");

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

        // 棋盘（放入 ScrollPane）
        boardPanel = new BoardPanel();
        boardPanel.setPreferredSize(new Dimension(900, 900));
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
        
     // —— 引擎模式 —— 
        JLabel engTitle = new JLabel("引擎模式");
        engTitle.setAlignmentX(Component.LEFT_ALIGNMENT);
        engTitle.setFont(new Font("Microsoft YaHei", Font.BOLD, 14));
        engTitle.setForeground(new Color(70, 45, 20));

        engineBox = new JComboBox<>(new String[]{"混合(v12)", "仅JS", "v3兼容(αβ)"});
        stylizeCombo(engineBox);
        engineBox.setSelectedIndex(0);
        engineBox.addActionListener(e -> {
            int idx = engineBox.getSelectedIndex();
            engineMode = (idx==0) ? EngineMode.MIXED_V12 : (idx==1 ? EngineMode.ONLY_JS : EngineMode.V3_COMPAT);
        });

        right.add(Box.createVerticalStrut(12));
        right.add(engTitle);
        right.add(Box.createVerticalStrut(6));
        right.add(engineBox);
        right.add(Box.createVerticalStrut(12));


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
        demoMode = false; showBetaOverlay = false;

        applyModeSettings();
        reset();
    }

    // 中止后台 AI 并清理渲染冻结
    private void abortAIAndCleanup() {
        aiAbort = true;
        try { Thread.sleep(50); } catch (InterruptedException ignored) {}
        aiAbort = false;

        // ★ 关键：推进版本，确保所有在此之前启动的 AI 线程即使晚到也无法提交
        synchronized (turnLock) { turnStamp++; }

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

            // 进入思考前记录“局面版本”
            final int stampAtStart = turnStamp;

            aiDeadlineNanos = System.nanoTime() + AI_TIME_SEC * 1_000_000_000L;
            aiThinking = true;
            lastBetaUpdateNs = 0L; // 允许立刻第一次重绘
            setBetaPV(Collections.emptyList());
            SwingUtilities.invokeLater(() -> aiTimerLabel.setText("AI: 思考中..."));

            // v3 前置：Threat Memory 更新 + 搜索视角（供评估用；JS 引擎本身不用）
            updateThreatMemory(threatHeatHumanVsAI, BLACK);
            searchMaxColor = WHITE;
            evalThreatHeat = threatHeatHumanVsAI;

            long start = System.currentTimeMillis();

            // v3 核心前置：直胜/挡胜/活三闸门/造势/TSS/死四过滤
            Point move = computeAIMoveDispatch(WHITE, true);
         // 不再直接调 jsEnginePickMove
            switch (engineMode){
                case ONLY_JS:
                    move = computeAIMove_JS_Only(WHITE);  // 带“立赢/挡赢 + 活三必堵”的入口
                    break;
                case V3_COMPAT:
                    move = computeAIMove_V3Compat(WHITE);
                    break;
                default: // MIXED_V12
                    move = computeAIMoveSmart_WhiteRoot();
            }
            if (move == null) move = new Point(SIZE / 2, SIZE / 2);

            // 若被“新对局/切换模式”中止，则直接退出
            if (aiAbort) {
                aiThinking = false;
                freezePaint = false;
                paintSnapshot = null;
                return;
            }

            // ★ 原子提交（带版本一致性校验）；若失败说明局面已变更或不该由 AI 落子 → 直接收尾退出
            if (!tryCommitAIMove(move, WHITE, stampAtStart)) {
                aiThinking = false;
                freezePaint = false;
                paintSnapshot = null;
                return;
            }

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
    
    /** 统一调度：根据 engineMode 派发到对应实现；isWhiteRootPVE=当前是否是 PVE 下白方根层 */
    private Point computeAIMoveDispatch(int color, boolean isWhiteRootPVE) {
        Point strictWin = findWinningMove(color);
        if (strictWin != null) {
            // 既然能赢，不需要任何后续计算，直接返回
            setBetaPVLive(Collections.singletonList(strictWin)); 
            return strictWin; 
        }
        switch (engineMode) {
            case ONLY_JS:   return computeAIMove_JS_Only(color);
            case V3_COMPAT: return computeAIMove_V3Compat(color);
            default: // MIXED_V12
                if (isWhiteRootPVE && color==WHITE) return computeAIMoveSmart_WhiteRoot();
                return computeAIMoveSmartForColor(color);
        }
    }

    /** 仅 JS 引擎（带：立赢/挡赢 + 活三/冲四必堵闸门 + 无意义死四过滤） */
    private Point computeAIMove_JS_Only(int color) {
        int foe = opponentOf(color);

        // 立赢/挡赢
        Point win = findWinningMove(color);
        if (win != null) { setBetaPVLive(Collections.singletonList(win)); return win; }
        Point blockWin = findWinningMove(foe);
        if (blockWin != null) { setBetaPVLive(Collections.singletonList(blockWin)); return blockWin; }

        // 活三/冲四 必堵（含跳三中点权重）
        Map<Point,Integer> must = collectMustBlocksFourOrLiveThree(foe);
        if (!must.isEmpty()) {
            Point block = pickBestLiveThreeBlocker(must, color);
            setBetaPVLive(buildPV1ply(color, block));
            return block;
        }

        // JS 建议（内部已做 Beta 实时；根层仍过滤“无意义死四延长”）
        Point js = jsEnginePickMove(color);
        if (js == null) {
            // 兜底：小αβ
            js = searchBestMoveV12_Simple(color, true);
        }
        updateBetaPVRoot(js, color);
        return js;
    }

    /** v3 兼容（不调用 JS；轻量 αβ + 安全闸门） */
    private Point computeAIMove_V3Compat(int color) {
        int foe = opponentOf(color);

        // 立赢/挡赢
        Point win = findWinningMove(color);
        if (win != null) { setBetaPVLive(Collections.singletonList(win)); return win; }
        Point blockWin = findWinningMove(foe);
        if (blockWin != null) { setBetaPVLive(Collections.singletonList(blockWin)); return blockWin; }

        // 活三/冲四 必堵
        Map<Point,Integer> must = collectMustBlocksFourOrLiveThree(foe);
        if (!must.isEmpty()) {
            Point block = pickBestLiveThreeBlocker(must, color);
            setBetaPVLive(buildPV1ply(color, block));
            return block;
        }

        // 旧风格搜索（根层过滤“死四延长”）
        Point best = searchBestMoveV12_Simple(color, true);
        if (best == null) best = new Point(SIZE/2, SIZE/2);
        updateBetaPVRoot(best, color);
        return best;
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
                    Point bm = computeAIMoveDispatch(BLACK, false);
                    if (bm == null) bm = new Point(SIZE / 2, SIZE / 2);

                    // 原子提交（Demo 不校验回合，但仍受 turnLock/turnStamp 保护）
                    if (!tryCommitMoveDemo(bm, BLACK)) { freezePaint = false; paintSnapshot = null; break; }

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
                    Point wm = computeAIMoveDispatch(WHITE, false);
                    if (wm == null) wm = new Point(SIZE / 2, SIZE / 2);

                    if (!tryCommitMoveDemo(wm, WHITE)) { freezePaint = false; paintSnapshot = null; break; }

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

    // ===== 工具 =====
    private static int opponentOf(int color){ return color==BLACK? WHITE: BLACK; }

 // =================（保留强制/防守纪律 + 轻量TSS + JS 引擎） =================
 // “—— 白方根层（PVE）——平衡“防守活三/死三 vs 造势/反击”
 // ===== v12JS：白方根层（带边想边画 + 进攻/防守权衡，避免无脑堵死三） =====
 // ================= 攻守取舍版：白方根入口 =================
 // ================= 白方根层（PVE） =================
    private Point computeAIMoveSmart_WhiteRoot() {
        final int ME  = WHITE;
        final int FOE = BLACK;

        // --- 1. 绝对胜利 (能连五直接连五) ---
        Point win = findWinningMove(ME);
        if (win != null) { setBetaPVLive(Collections.singletonList(win)); return win; }

        // --- 2. 绝对防守 (对手连五必须堵) ---
        Point blockWin = findWinningMove(FOE);
        if (blockWin != null) { setBetaPVLive(Collections.singletonList(blockWin)); return blockWin; }
        
        // --- 3. 威胁处理 (对手活三/冲四必须堵) ---
        Map<Point,Integer> oppMust = collectMustBlocksFourOrLiveThree(FOE);
        if (!oppMust.isEmpty()) {
            // 尝试VCF反杀 (仅当有威胁时才冒这个险)
            Point vcfWin = proveVCFOrVCT(ME, 12, 2); 
            if (vcfWin != null) {
                setBetaPVLive(buildPV1ply(ME, vcfWin)); 
                return vcfWin;
            }
            // 否则必须防守
            Point bestBlock = pickBestLiveThreeBlocker(oppMust, ME);
            setBetaPVLive(buildPV1ply(ME, bestBlock));
            return bestBlock;
        }

        // --- 4. 【新增/修复】绝对进攻：无压力时，有活四直接走！ ---
        // 这解决了“AI有活三却不走”的问题。只要对手没威胁，这里会强制AI去造活四。
        Point killer = findLiveFourAttack(ME);
        if (killer != null) {
            setBetaPVLive(buildPV1ply(ME, killer));
            return killer;
        }

        // --- 5. TSS (强迫手搜索) ---
        Point tss = tssPickMoveIfAny(ME);
        if (tss != null) { setBetaPVLive(buildPV1ply(ME, tss)); return tss; }

        // --- 6. 开局/微调 ---
        if(tinyGuide) {
            Point opn = tinyOpeningGuide(ME);
            if (opn != null) { setBetaPVLive(buildPV1ply(ME, opn)); return opn; }
        }

        // --- 7. 常规思考 (JS Engine + AlphaBeta) ---
        Point move = null;
        ForkPlan plan = findTwoStepDoubleThreatPlan(ME, 14);
        if (plan != null) {
            move = plan.prep;
            setBetaPVLive(Arrays.asList(plan.prep, plan.finish));
        }

        if (move == null) {
            Point jsMove = jsEnginePickMove(ME);
            Point abMove = searchBestMoveV12_Simple(ME, true);

            // 优先信 JS，除非它是瞎走的
            if (jsMove != null && isStrongForcingMove(jsMove, ME)) {
                move = jsMove;
            } else {
                int sJS = (jsMove != null) ? quickEvalAfterPlacing(jsMove, ME) : -999999;
                int sAB = (abMove != null) ? quickEvalAfterPlacing(abMove, ME) : -999999;
                if (jsMove != null && sJS >= sAB - 500) move = jsMove;
                else move = abMove;
            }
        }

        updateBetaPVRoot(move, ME);
        return move;
    }


    /** * 通用/黑方根层：
     */
    private Point computeAIMoveSmartForColor(int color) {
        int foe = opponentOf(color);

        // 1. 赢
        Point win = findWinningMove(color);
        if (win != null) { setBetaPVLive(Collections.singletonList(win)); return win; }
        
        // 2. 堵连五
        Point blockWin = findWinningMove(foe);
        if (blockWin != null) { setBetaPVLive(Collections.singletonList(blockWin)); return blockWin; }
        
        // 3. 堵威胁
        Map<Point,Integer> oppMust = collectMustBlocksFourOrLiveThree(foe);
        if (!oppMust.isEmpty()) {
            Point vcfWin = proveVCFOrVCT(color, 12, 2);
            if (vcfWin != null) { setBetaPVLive(buildPV1ply(color, vcfWin)); return vcfWin; }
            Point bestBlock = pickBestLiveThreeBlocker(oppMust, color);
            setBetaPVLive(buildPV1ply(color, bestBlock));
            return bestBlock;
        }

        // 4. 【新增】绝对进攻：造活四
        Point killer = findLiveFourAttack(color);
        if (killer != null) {
            setBetaPVLive(buildPV1ply(color, killer));
            return killer;
        }

        // 5. TSS
        Point tss = tssPickMoveIfAny(color);
        if (tss != null) { setBetaPVLive(buildPV1ply(color, tss)); return tss; }

        // 6. 常规
        if(tinyGuide) {
            Point opn = tinyOpeningGuide(color);
            if (opn != null) { setBetaPVLive(buildPV1ply(color, opn)); return opn; }
        }
        
        Point move = null;
        ForkPlan plan = findTwoStepDoubleThreatPlan(color, 14);
        if (plan != null) {
            move = plan.prep;
            setBetaPVLive(Arrays.asList(plan.prep, plan.finish));
        }

        if (move == null) {
            Point jsMove = jsEnginePickMove(color);
            Point abMove = searchBestMoveV12_Simple(color, true);

            if (jsMove != null && isStrongForcingMove(jsMove, color)) {
                move = jsMove;
            } else {
                int sJS = (jsMove != null) ? quickEvalAfterPlacing(jsMove, color) : -999999;
                int sAB = (abMove != null) ? quickEvalAfterPlacing(abMove, color) : -999999;
                int tolerance = (difficulty == 2) ? 1000 : 0; 
                if (jsMove != null && sJS >= sAB - tolerance) move = jsMove;
                else move = abMove;
            }
        }
        
        updateBetaPVRoot(move, color);
        return move;
    }
    
    /** v3 兼容根层（纯 αβ + v3 评估 + 更硬的活三/做四规则） */
    private Point computeMoveV3Compat(int myColor){
        int foe = opponentOf(myColor);

        // 1) 立赢/挡赢（硬规则）
        Point win = findWinningMove(myColor);
        if (win != null) return win;
        Point blockWin = findWinningMove(foe);
        if (blockWin != null) return blockWin;

        // 2) 若对手存在活三/一步成四压力：先尝试“安全做四”，否则再堵
        Map<Point,Integer> mustBlocks = collectMustBlocksFourOrLiveThree(foe);
        if (!mustBlocks.isEmpty()){
            // 我方就地把活三→四（只要安全，就优先强攻）
            Point up4 = bestLiveFourUpgrade(myColor);
            if (up4 != null && !losesIfIgnoreOpponentLiveThree(myColor, up4)) {
                return up4;
            }
            // 做不到或不安全 → 堵（优先中间杀点/多堵/顺手造势）
            return pickBestLiveThreeBlocker(mustBlocks, myColor);
        }

        // 3) 平局面：用 v3 的 αβ + evaluateDynamic
        //    （不开“无意义死四”根层过滤，保持 v3 更激进的造势）
        List<Point> cand = genCandidates();
        if (cand.isEmpty()) return new Point(SIZE/2, SIZE/2);

        int bestScore = Integer.MIN_VALUE/4;
        Point best = null;

        int old = searchMaxColor;
        searchMaxColor = myColor;

        for (Point p : cand){
            if (board[p.x][p.y] != EMPTY) continue;
            board[p.x][p.y] = myColor;
            int sc = checkWin(p.x, p.y, myColor) ? Integer.MAX_VALUE/16
                    : alphabetaIterative(DEPTH[difficulty], Integer.MIN_VALUE/4, Integer.MAX_VALUE/4, false);
            board[p.x][p.y] = EMPTY;
            if (sc > bestScore){ bestScore = sc; best = p; }
            if (System.nanoTime() >= aiDeadlineNanos) break;
        }
        searchMaxColor = old;
        return (best != null) ? best : cand.get(0);
    }

    
 // === 辅助：计算“落子后对手的必应点个数”（四端点 + 双活三端点去重后数量）===
    private int forcedReplyCountAfter(int x, int y, int myColor) {
        if (!inBoard(x,y) || board[x][y] != EMPTY) return 0;
        board[x][y] = myColor;

        // 我方此手制造的强迫信息
        ThreatInfo ti = analyzeThreatCreatedAt(x, y, myColor);
        // 已有函数：ti.forcedReplies() 把活四/冲四端点收集；当只有双活三时也会把各端点列入
        List<Point> replies = ti.forcedReplies();

        board[x][y] = EMPTY;

        // 去重后的大小
        LinkedHashSet<String> uniq = new LinkedHashSet<>();
        for (Point p: replies) uniq.add(p.x + "#" + p.y);
        return uniq.size();
    }

    // === 辅助：找“生成双威胁”的候选（强攻优先），按攻击优先级排序后给出最好的一步 ===
    private Point findDoubleThreatMove(int color) {
        List<Point> cand = genCandidates();
        Point best = null;
        int bestScore = Integer.MIN_VALUE;

        for (Point p : cand) {
            if (board[p.x][p.y] != EMPTY) continue;
            if (isWorthlessDeadFourExtension(p.x, p.y, color)) continue; // 避免无意义四延长
            int cnt = forcedReplyCountAfter(p.x, p.y, color);
            if (cnt >= 2) {
                // 评分：cnt 越大越好；再叠加进攻优先级（没有就给 0）
                int s = 4000 * cnt + safeOffensivePriority(p, color);
                if (s > bestScore) { bestScore = s; best = p; }
            }
        }
        return best;
    }
    
 // 我方是否存在“更强反威胁”（立赢/活四/冲四/双活三之一）
    private Point findOurStrongCounter(int me) {
        List<Point> cs = genCandidates(); // 你现有的候选
        for (Point p : cs) {
            if (isStrongForcingMove(p, me)) return p;
        }
        return null;
    }

    // 既能“堵住对手的活三/冲四”，又能提升我方攻击潜力的点（防中有攻）
    private Point findBlockAndBuild(int me, Set<Point> oppMustBlockSet) {
        List<Point> cs = genCandidates();
        Point best = null;
        int bestGain = Integer.MIN_VALUE/4;
        for (Point p : cs) {
            if (!oppMustBlockSet.contains(p)) continue; // 只看能堵的点
            // 用“堵前后”的进攻增益做度量（你已有 quickEvalAfterPlacing）
            int s = quickEvalAfterPlacing(p, me);
            // 适度偏好“能做出我方强威胁雏形”的点
            int bonus = 0;
            if (createsOpenThreeOrFour(p.x, p.y, me)) bonus += 15_000;
            if (createsDoubleLiveThreeProto(p.x, p.y, me)) bonus += 25_000;
            int gain = s + bonus;
            if (gain > bestGain) { bestGain = gain; best = p; }
        }
        return best;
    }

 // 可直接用 quickPatternProbe 版本，可以调用已有的计数函数
    private boolean createsOpenThreeOrFour(int x, int y, int me){
        int bits = quickPatternProbeAfter(x, y, me);
        return (bits & (PAT_OPEN_THREE | PAT_OPEN_FOUR)) != 0;
    }

    private boolean createsDoubleLiveThreeProto(int x,int y,int me){
        return countLiveThreesAfter(x,y,me) >= 2;
    }

    
 // 把一组候选点变成 {Point -> 固定权值} 的 Map，方便与“必须堵”的集合统一接口
    private Map<Point,Integer> mapWithUniformScore(Set<Point> pts, int weight){
        Map<Point,Integer> m = new HashMap<>();
        for (Point p : pts) m.put(p, weight);
        return m;
    }
    
 // ===== 小工具：快速探针 + 轻量落子/撤回 =====
    private boolean isEmpty(int x, int y) {
        return inBoard(x, y) && board[x][y] == EMPTY;
    }
    private void placeSilent(int x, int y, int color) {
        board[x][y] = color;
    }
    private void undoSilent(int x, int y) {
        board[x][y] = EMPTY;
    }

    /** 在 (x,y) 已经放置了 me 的前提下，探测是否产生“开三/开四”，返回位掩码 */
    private int quickPatternProbe(int x, int y, int me) {
        int bits = 0;
        int[][] dirs = {{1,0},{0,1},{1,1},{1,-1}};
        for (int[] d : dirs) {
            int a = countDirPlaced(x, y, d[0], d[1], me);
            int b = countDirPlaced(x, y, -d[0], -d[1], me);
            int cnt = 1 + a + b;

            int ex1x = x + (a + 1) * d[0], ex1y = y + (a + 1) * d[1];
            int ex2x = x - (b + 1) * d[0], ex2y = y - (b + 1) * d[1];
            boolean o1 = inBoard(ex1x, ex1y) && board[ex1x][ex1y] == EMPTY;
            boolean o2 = inBoard(ex2x, ex2y) && board[ex2x][ex2y] == EMPTY;

            if (cnt == 4 && (o1 || o2)) bits |= PAT_OPEN_FOUR;   // 活四/冲四
            if (cnt == 3 &&  o1 && o2 ) bits |= PAT_OPEN_THREE;  // 开三
        }
        return bits;
    }

    /** 你原来调用的 after 版本，这里用轻量落子/撤回即可 */
    private int quickPatternProbeAfter(int x, int y, int me) {
        if (!isEmpty(x, y)) return 0;
        placeSilent(x, y, me);
        int bits = quickPatternProbe(x, y, me);
        undoSilent(x, y);
        return bits;
    }
    
    /** 统计：假设在 (x,y) 落下 color 之后，当前位置能形成的“活三”（两端均开、连续3）的条数 */
    private int countLiveThreesAfter(int x, int y, int color) {
        if (!inBoard(x, y) || board[x][y] != EMPTY) return 0;
        board[x][y] = color;                               // 临时落子
        ThreatInfo ti = analyzeThreatCreatedAt(x, y, color);
        board[x][y] = EMPTY;                               // 还原
        return ti.liveThreeCount;                          // 与你在 analyzeThreatCreatedAt 中的定义保持一致
    }


    // === 辅助：找“既封关键威胁，又能顺手造势”的防守点（混合防攻）===
    private Point findHybridDefence(int myColor) {
        int foe = opponentOf(myColor);
        Map<Point,Integer> blockers = collectOpponentImmediateFourCells(foe);
        if (blockers.isEmpty()) return null;

        Point best = null;
        int bestScore = Integer.MIN_VALUE;

        for (Map.Entry<Point,Integer> e : blockers.entrySet()) {
            Point c = e.getKey();
            if (board[c.x][c.y] != EMPTY) continue;

            int forced = forcedReplyCountAfter(c.x, c.y, myColor); // 我方顺手能造出几个必应点
            int syn = scoreDefenceMoveWithSynergy(c, myColor);    // 你已有的“多堵+造势”评分
            // 复合评分：多堵基础 + 我方必应倍数权重 + 原有协同
            int sc = 600 * Math.max(1, e.getValue()) + 2500 * forced + syn;

            if (sc > bestScore) { bestScore = sc; best = c; }
        }
        return best;
    }

    // === 辅助：安全版 offensivePriority===
    private int safeOffensivePriority(Point p, int myColor) {
        try {
            // 你若已有 offensivePriority(Point,int) 则优先调原函数
            return offensivePriority(p, myColor);
        } catch (Throwable ignore) {
            // 兜底：简单估计
            int pot = countPatternPotential(p.x, p.y, myColor);
            int immFours = countImmediateFourDirsAfterPlacing(p.x, p.y, myColor);
            int center = Math.abs(p.x - SIZE/2) + Math.abs(p.y - SIZE/2);
            return 300*pot + 1200*immFours - 8*center;
        }
    }

    // === 辅助：非常早期（总手数很少）的小开局指引 ===
    private Point tinyOpeningGuide(int color) {
        // 手数少时给一点“书化”倾向：黑走天元；白/黑都优先造双威胁潜力
        if (moves.isEmpty()) {
            // 黑先手：天元
            if (color == BLACK && board[SIZE/2][SIZE/2] == EMPTY)
                return new Point(SIZE/2, SIZE/2);
        }
        if (moves.size() <= 4) {
            Point fork = findDoubleThreatMove(color);
            if (fork != null) return fork;
            // 或者挑一个进攻优先级最高的点
            List<Point> cand = genCandidates();
            cand.sort((a,b) -> Integer.compare(safeOffensivePriority(b,color),
                                                safeOffensivePriority(a,color)));
            for (Point p: cand) {
                if (board[p.x][p.y]==EMPTY && !isWorthlessDeadFourExtension(p.x,p.y,color))
                    return p;
            }
        }
        return null;
    }
    
 // ------------ 小工具结构 ------------
    private static final class ScoredMove {
        final Point p; final int score;
        ScoredMove(Point p, int s){ this.p=p; this.score=s; }
    }

    
 // 取以 (x,y) 为中心、半径 r 的邻近空位（按与中心的曼哈顿距离升序）
    private List<Point> neighborsAround(int x, int y, int r) {
        ArrayList<Point> out = new ArrayList<>();
        for (int dx = -r; dx <= r; dx++) {
            for (int dy = -r; dy <= r; dy++) {
                if (dx == 0 && dy == 0) continue;
                int nx = x + dx, ny = y + dy;
                if (inBoard(nx, ny) && board[nx][ny] == EMPTY) {
                    out.add(new Point(nx, ny));
                }
            }
        }
        out.sort(Comparator.comparingInt(p -> Math.abs(p.x - x) + Math.abs(p.y - y)));
        return out;
    }

    /**
     * 评分：假设“当前局面已在 (x,y) 落下 myColor”，统计其周围空点里：
     *   - 下一手我在该空点落子可直接形成“活三”的个数（× U2_NEXT_L3）
     *   - 下一手我在该空点落子可直接形成“冲四/活四”的个数（× U2_NEXT_FOUR）
     *   并对空点按中心性做轻微折扣（越靠中越好）。
     * 说明：这就是把“活二→活三/四”的**两步连锁（VC2）**转为本手的潜力分。
     * 参数 alreadyPlaced = true 表示外部已经把 (x,y) 放上棋了；否则函数内部临时放上再还原。
     */
    private int scoreOpenTwoPotentialAround(int x, int y, int myColor, boolean alreadyPlaced) {
        if (!alreadyPlaced) board[x][y] = myColor;

        int score = 0;
        List<Point> neigh = neighborsAround(x, y, U2_SCAN_NEI);
        int limit = Math.min(U2_SCAN_CAP, neigh.size());

        for (int i = 0; i < limit; i++) {
            if (System.nanoTime() >= aiDeadlineNanos) break;
            Point q = neigh.get(i);
            if (board[q.x][q.y] != EMPTY) continue;

            board[q.x][q.y] = myColor;
            ThreatInfo ti = analyzeThreatCreatedAt(q.x, q.y, myColor);
            // “下一手”若能直接成四/活四，价值更高；其次是能成活三
            int s = 0;
            if (ti.fourEnds >= 1)      s += U2_NEXT_FOUR;
            if (ti.liveThreeCount >= 1) s += U2_NEXT_L3;

            // 中央性轻扣
            s -= U2_CENTER_PEN * (Math.abs(q.x - SIZE/2) + Math.abs(q.y - SIZE/2));
            score += s;

            board[q.x][q.y] = EMPTY;
        }

        if (!alreadyPlaced) board[x][y] = EMPTY;
        return score;
    }


    private ScoredMove pickBestAttackMove(int color){
        List<Point> cand = genCandidates();
        if (cand.isEmpty()) return new ScoredMove(new Point(SIZE/2, SIZE/2), 0);
        Point best = null; int bestS = Integer.MIN_VALUE/4;
        for (Point p : cand){
            int s = scoreAttackMove(color, p);
            if (s > bestS){
                bestS = s; best = p;
                // 边想边画：把“当前最佳”的 1-ply 主线画出来
                setBetaPVLive(buildPV1ply(color, p));
            }
            if (System.nanoTime() >= aiDeadlineNanos) break; // 防超时
        }
        return (best != null) ? new ScoredMove(best, bestS) : null;
    }

    private int scoreAttackMove(int color, Point p){
        if (board[p.x][p.y] != EMPTY) return Integer.MIN_VALUE/4;

        // 直接胜
        board[p.x][p.y] = color;
        boolean winNow = checkWin(p.x, p.y, color);
        board[p.x][p.y] = EMPTY;
        if (winNow) return 1_000_000_000;

        // 无意义四延长直接丢弃
        if (isWorthlessDeadFourExtension(p.x, p.y, color)) return -999_999;

        // —— 新威胁分析（本手）
        board[p.x][p.y] = color;
        ThreatInfo ti = analyzeThreatCreatedAt(p.x, p.y, color);
        board[p.x][p.y] = EMPTY;

        // —— “下一手一着成四”的粗分叉潜力（已有逻辑）
        int fork1 = 0;
        List<Point> neigh = genCandidates();
        int cap = Math.min(12, neigh.size());
        for (int i=0; i<cap; i++){
            Point q = neigh.get(i);
            if (board[q.x][q.y]==EMPTY) fork1 += countImmediateFourDirsAfterPlacing(q.x, q.y, color);
        }

        int pot = countPatternPotential(p.x, p.y, color);
        int center = Math.abs(p.x - SIZE/2) + Math.abs(p.y - SIZE/2);

        // —— ★ 新增：活二（VC2）潜力——本手落子后，下一手我能否“升级成活三/冲四”
        int u2Score = scoreOpenTwoPotentialAround(p.x, p.y, color, /*alreadyPlaced*/false);

        // 权重：四/双四 > 双三 > 单三 > 分叉潜力 > 活二升级潜力 > 形势潜力 > 中央性
        int score = 0;
        score += (ti.fourEnds >= 2) ? 6_000_000 : 0;      // 双四
        score += (ti.fourEnds == 1) ? 5_000_000 : 0;      // 冲四/活四
        score += (ti.liveThreeCount >= 2) ? 1_800_000 : 0;// 双活三
        score += (ti.liveThreeCount == 1) ?   900_000 : 0;// 单活三
        score += 55_000 * fork1;
        score += u2Score;                                  // ★ 新增项：VC2→VC3 潜力
        score += 12_000 * pot;
        score -= 8_000 * center;

        return score;
    }


    // ------------ 最佳防守（紧急度） ------------
    // 返回：需要去防的点 & 紧急度（越大越必须防）
 // ------------ 最佳防守（加入“危险死四预备手”处理，加入“活三端点”统一必堵） ------------
    private ScoredMove pickBestDefenceMove(int myColor){
        int foe = opponentOf(myColor);

        // 0) 对手立赢 → 必防
        Point win = findWinningMove(foe);
        if (win != null) return new ScoredMove(win, 50_000_000);

        // 0.5) 两步分叉计划
        {
            ForkPlan oppPlan = findTwoStepDoubleThreatPlan(foe, 14);
            if (oppPlan != null) {
                Point deny = oppPlan.prep;
                if (board[deny.x][deny.y] == EMPTY) {
                    int urgency = 1_800_000 + 200_000 * Math.max(2, oppPlan.replies);
                    return new ScoredMove(deny, urgency);
                }
            }
        }

        // 1) 统一必堵集：一着成四 + 活三端点
        Map<Point,Integer> threats = collectMustBlocksFourOrLiveThree(foe);
        if (!threats.isEmpty()){
            Point block = pickBestLiveThreeBlocker(threats, myColor);
            int worstDir = 0; for (int v : threats.values()) worstDir = Math.max(worstDir, v);
            int urgency = 3_000_000 + 400_000 * (worstDir-1);
            return new ScoredMove(block, urgency);
        }

        // 1.5) 危险死四预备手（保持原有）
        {
            Point bestDeny = null;
            int bestScore = Integer.MIN_VALUE/4;
            List<Point> cand = genCandidates();
            for (Point prep : cand){
                if (System.nanoTime() >= aiDeadlineNanos) break;
                if (board[prep.x][prep.y] != EMPTY) continue;

                board[prep.x][prep.y] = foe;
                int hitDirs = 0;
                int[][] dirs = {{1,0},{0,1},{1,1},{1,-1}};
                for (int[] d : dirs){
                    int a = countDirPlaced(prep.x, prep.y, d[0], d[1], foe);
                    int b = countDirPlaced(prep.x, prep.y, -d[0], -d[1], foe);
                    int cnt = 1 + a + b;
                    if (cnt == 4){
                        int ex1x = prep.x + (a+1)*d[0], ex1y = prep.y + (a+1)*d[1];
                        int ex2x = prep.x - (b+1)*d[0], ex2y = prep.y - (b+1)*d[1];
                        boolean o1 = inBoard(ex1x,ex1y) && board[ex1x][ex1y] == EMPTY;
                        boolean o2 = inBoard(ex2x,ex2y) && board[ex2x][ex2y] == EMPTY;
                        if (!o1 && !o2) hitDirs++;
                    }
                }
                boolean dangerous = false;
                if (hitDirs > 0){
                    if (findWinningMove(foe) != null) dangerous = true;
                    else {
                        ThreatMove tm = bestForcingMove(foe);
                        if (tm != null){
                            board[tm.move.x][tm.move.y] = foe;
                            boolean winNow = checkWin(tm.move.x, tm.move.y, foe);
                            board[tm.move.x][tm.move.y] = EMPTY;
                            if (winNow) dangerous = true;
                            else {
                                TssParams P = tssParamsForDifficulty();
                                dangerous = tssDfs(foe, 1, P, analyzeThreatCreatedAt(tm.move.x, tm.move.y, foe).forcedReplies());
                            }
                        }
                        if (!dangerous){
                            ForkPlan plan = findTwoStepDoubleThreatPlan(foe, 10);
                            if (plan != null && plan.prep.equals(prep)) dangerous = true;
                        }
                    }
                }
                board[prep.x][prep.y] = EMPTY;
                if (dangerous){
                    int urgency = 1_400_000 + 120_000 * hitDirs;
                    int sc = urgency + scoreDefenceMoveWithSynergy(prep, myColor);
                    if (sc > bestScore){ bestScore = sc; bestDeny = prep; }
                }
            }
            if (bestDeny != null) return new ScoredMove(bestDeny, bestScore);
        }

        // 2) “死三可升级”保持原逻辑
        boolean canUpgrade = false;
        List<Point> cand = genCandidates();
        for (Point p : cand){
            if (System.nanoTime() >= aiDeadlineNanos) break;
            board[p.x][p.y] = foe;
            ThreatInfo ti = analyzeThreatCreatedAt(p.x, p.y, foe);
            board[p.x][p.y] = EMPTY;
            if (ti.fourEnds >= 1){ canUpgrade = true; break; }
        }
        if (canUpgrade){
            ThreatMove myForcing = bestForcingMove(myColor);
            if (myForcing != null) {
                board[myForcing.move.x][myForcing.move.y] = myColor;
                ThreatInfo myTi = analyzeThreatCreatedAt(myForcing.move.x, myForcing.move.y, myColor);
                board[myForcing.move.x][myForcing.move.y] = EMPTY;
                boolean iHaveRealThreat = (myTi.fourEnds >= 1) || (myTi.liveThreeCount >= 2);
                if (iHaveRealThreat) return null;
            }
            Point best = bestDefenceBySynergy(cand, myColor);
            if (best != null) return new ScoredMove(best, 600_000);
        }
        return null;
    }




 // ================== Beta 轨迹节流刷新 + 轻量AB搜索（不依赖外部alphabeta） ==================

    /** 30ms节流，避免频繁重绘 */
    private long betaLastPaintNanos = 0L;

    /** 轻量候选生成（拷贝原有 genCandidates 的输出即可直接用） */
    private List<Point> genCandidatesLite() { return genCandidates(); }

    // ===== JS 引擎调用：按当前棋面重建内部状态并搜索 =====
    private Point jsEnginePickMove(int color) {
        // 设定 JS 模式
        String mode = (difficulty==0) ? "novice" : (difficulty==1 ? "medium" : "expert");
        String colorStr = (color==WHITE ? "white" : "black");

        jsCore.ini(mode, colorStr);
        jsCore.setDeadline(aiDeadlineNanos, () -> aiAbort);

        // 把当前棋面同步到引擎（直接全盘喂入）
        for (int x=0;x<SIZE;x++)
            for (int y=0;y<SIZE;y++)
                if (board[x][y] != EMPTY)
                    jsCore.watch(x, y, (board[x][y]==BLACK) ? "black" : "white");

        // 搜索（内部实时推送 BetaPV）
        Point best = jsCore.move();
        if (best == null) return searchBestMoveV12_Simple(color, true); // 根层过滤无意义四延长

        // 根层禁止“无意义死四延长”：若命中则换候选
        if (isWorthlessDeadFourExtension(best.x, best.y, color)) {
            // 退而求其次：挑一个非无意义点
            List<Point> cand = genCandidates();
            for (Point p : cand) {
                if (!isWorthlessDeadFourExtension(p.x, p.y, color)) { best = p; break; }
            }
        }
        return best;
    }
    
 // —— 快速评价：假设在 p 落子后（以 color 为我方视角）得到的静态评分
    private int quickEvalAfterPlacing(Point p, int color) {
        int oldView = searchMaxColor;
        double[][] oldEvalHeat = evalThreatHeat; // 同一引用即可
        searchMaxColor = color;
        board[p.x][p.y] = color;
        int v = checkWin(p.x, p.y, color) ? Integer.MAX_VALUE/8 : evaluateDynamic();
        board[p.x][p.y] = EMPTY;
        searchMaxColor = oldView;
        evalThreatHeat = oldEvalHeat;
        return v;
    }

    // —— 精简的“最佳着法”搜索（小αβ），支持根层过滤“无意义四延长”
    private Point searchBestMoveV12_Simple(int side, boolean rootFilterWorthlessDead4) {
        List<Point> cand = genCandidates();
        if (cand.isEmpty()) return new Point(SIZE/2, SIZE/2);

        int bestScore = Integer.MIN_VALUE/4;
        Point best = null;
        for (Point p : cand) {
            if (System.nanoTime() >= aiDeadlineNanos) break;
            if (rootFilterWorthlessDead4 && isWorthlessDeadFourExtension(p.x, p.y, side)) continue;

            board[p.x][p.y] = side;
            int sc = checkWin(p.x, p.y, side) ? Integer.MAX_VALUE/16
                    : alphabetaIterative(DEPTH[difficulty], Integer.MIN_VALUE/4, Integer.MAX_VALUE/4, false);
            board[p.x][p.y] = EMPTY;

            if (sc > bestScore) { bestScore = sc; best = p; }
        }
        return (best != null) ? best : cand.get(0);
    }

    private Point greedyOne(int color) {
        int foe = opponentOf(color);
        Point win = findWinningMove(color); if (win != null) return win;
        Point block = findWinningMove(foe); if (block != null) return block;
        Point dbl3 = findDoubleThreeCell(color); if (dbl3 != null) return dbl3;
        Point pat = findAggressivePatternMove(color); if (pat != null) return pat;
        List<Point> c = genCandidates();
        return c.isEmpty() ? null : c.get(0);
    }
    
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
            if (checkWin(m.x, m.y, color)) break;
            color = opponentOf(color);
        }
        // 撤回
        for (int i = pv.size() - 1; i >= 0; i--) {
            Point q = pv.get(i);
            board[q.x][q.y] = EMPTY;
        }
        return pv;
    }

 // 最终/阶段性一次性更新（结束时会调它）
    private void setBetaPV(List<Point> pv) {
        // 先存起来（即使此刻 Beta 关闭，后面点“Beta on”也能立刻看到）
        betaPV = (pv == null) ? Collections.emptyList() : pv;
        // 只要用户开了 Beta，就触发一次重绘；不再依赖 aiThinking
        if (showBetaOverlay && boardPanel != null) {
            SwingUtilities.invokeLater(boardPanel::repaint);
        }
    }

    // 边想边画：带节流（默认 ~50 FPS）
    private void setBetaPVLive(List<Point> pv) {
        // 先存数据，千万不要因为 Beta 目前是 off 或 aiThinking==false 就 return
        betaPV = (pv == null) ? Collections.emptyList() : pv;

        // 仅当 Beta 打开时才去重绘（节流 20ms）
        if (showBetaOverlay && boardPanel != null) {
            long now = System.nanoTime();
            if (now - lastBetaUpdateNs >= 20_000_000L) { // 20ms
                lastBetaUpdateNs = now;
                SwingUtilities.invokeLater(boardPanel::repaint);
            }
        }
    }

    // 构造一个轻量 PV：根着 +（若有）对手的一个必应
    private List<Point> buildPV1ply(int myColor, Point myMove){
        if (myMove == null) return Collections.emptyList();
        List<Point> pv = new ArrayList<>();
        pv.add(new Point(myMove));
        board[myMove.x][myMove.y] = myColor;

        ThreatInfo ti = analyzeThreatCreatedAt(myMove.x, myMove.y, myColor);
        List<Point> replies = ti.fourEnds >= 1 ? ti.fourReply
                             : (ti.liveThreeCount >= 2 ? ti.liveThreeEnds : Collections.emptyList());
        if (!replies.isEmpty()) pv.add(new Point(replies.get(0)));

        board[myMove.x][myMove.y] = EMPTY;
        return pv;
    }

    // 为根部候选刷新一条实时 Beta 线（复用 buildLightweightPV 也可）
    private void updateBetaPVRoot(Point rootMove, int color){
        setBetaPVLive(buildLightweightPV(rootMove, color, 4));
    }

    
 // === Minimal Alpha-Beta (与旧版保持兼容的签名) ===
    private int alphabetaIterative(int depth, int alpha, int beta, boolean maxTurn) {
        // 时间预算/深度到底
        if (System.nanoTime() >= aiDeadlineNanos || depth == 0) return evaluateDynamic();

        // 生成候选
        List<Point> cand = genCandidates();
        if (cand.isEmpty()) return evaluateDynamic();

        int me  = searchMaxColor;
        int foe = (me == BLACK ? WHITE : BLACK);

        if (maxTurn) {
            // 我方层：最大化
            int best = Integer.MIN_VALUE / 4;
            for (Point p : cand) {
                if (System.nanoTime() >= aiDeadlineNanos) break;
                board[p.x][p.y] = me;
                int sc = checkWin(p.x, p.y, me)
                        ? Integer.MAX_VALUE / 16
                        : alphabetaIterative(depth - 1, alpha, beta, false);
                board[p.x][p.y] = EMPTY;

                if (sc > best) best = sc;
                if (best > alpha) alpha = best;
                if (alpha >= beta) break; // 剪枝
            }
            return best;
        } else {
            // 对手层：最小化
            int best = Integer.MAX_VALUE / 4;
            for (Point p : cand) {
                if (System.nanoTime() >= aiDeadlineNanos) break;
                board[p.x][p.y] = foe;
                int sc = checkWin(p.x, p.y, foe)
                        ? Integer.MIN_VALUE / 16
                        : alphabetaIterative(depth - 1, alpha, beta, true);
                board[p.x][p.y] = EMPTY;

                if (sc < best) best = sc;
                if (best < beta) beta = best;
                if (alpha >= beta) break; // 剪枝
            }
            return best;
        }
    }


    // ===== 评估/启发与候选 =====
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
        if (cnt==3) return open==2 ? (offensive? 14_000 : 7_000) : 50;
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
    
 // 识别 .XX.X. / .X.XX.（两端必须为空，中间不能有对方子）
    private boolean isJumpAliveThreeWindow(int[] w, int me, int opp) {
        // w 长度==6
        if (!(w[0]==EMPTY && w[5]==EMPTY)) return false;
        for (int k=1;k<=4;k++) if (w[k]==opp) return false;

        boolean pat1 = (w[1]==me && w[2]==me && w[3]==EMPTY && w[4]==me); // .XX.X.
        boolean pat2 = (w[1]==me && w[2]==EMPTY && w[3]==me && w[4]==me); // .X.XX.
        return pat1 || pat2;
    }

    // 返回需要“**立刻**堵住”的点（中洞位），作为必堵集合
    private List<Point> collectJumpAliveThreeHoles(int color) {
        int me = color;
        int opp = (color==BLACK?WHITE:BLACK);
        List<Point> holes = new ArrayList<>();

        for (int r=0;r<SIZE;r++){
            for (int c=0;c<SIZE;c++){
                for (int[] d : DIRS){
                    // 在该方向上滑动长度为6的窗口
                    for (int s=-5; s<=0; s++){
                        int[] w = new int[6];
                        boolean good=true;
                        for (int t=0;t<6;t++){
                            int rr = r + (s+t)*d[0];
                            int cc = c + (s+t)*d[1];
                            if (rr<0||rr>=SIZE||cc<0||cc>=SIZE){ good=false; break; }
                            w[t] = board[rr][cc]; // 你的棋盘数组
                        }
                        if (!good) continue;

                        if (isJumpAliveThreeWindow(w, opp, me)) {
                            // 找到“中洞位”并加入 holes
                            // .XX.X. 的洞在 w[3]；.X.XX. 的洞在 w[2]
                            int holeIdx = (w[1]==opp && w[2]==opp && w[3]==EMPTY && w[4]==opp) ? 3 : 2;
                            int hr = r + (s+holeIdx)*d[0];
                            int hc = c + (s+holeIdx)*d[1];
                            if (board[hr][hc]==EMPTY) holes.add(new Point(hr,hc));
                        }
                    }
                }
            }
        }
        return holes;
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
    /**
     * 寻找“一击必杀”或“巨大优势”的进攻点（仅在无防守压力时调用）。
     * 核心逻辑：寻找能直接形成“活四”（两端开）的点。这是必胜前兆。
     */
    private Point findLiveFourAttack(int color) {
        // 使用 genCandidates() 缩小搜索范围，提高效率
        List<Point> cand = genCandidates();
        
        for (Point p : cand) {
            if (board[p.x][p.y] != EMPTY) continue;
            
            // 尝试落子
            board[p.x][p.y] = color;
            ThreatInfo ti = analyzeThreatCreatedAt(p.x, p.y, color);
            board[p.x][p.y] = EMPTY;

            // 如果这步棋能形成“至少一个活四端点”（即形成活四），或者“双冲四”（fourEnds>=2）
            // 这通常意味着必胜（除非对手能下一手反杀，但我们在Root里已经排除了对手威胁）
            if (ti.fourEnds >= 1) { // 只要有活四潜力，直接拿下
                return p;
            }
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
    
    /** 玩家/常规提交：校验回合与落点合法，原子入盘并自增 turnStamp */
    private boolean tryCommitMove(Point p, int color){
        if (p == null) return false;
        synchronized (turnLock){
            if (gameOver || !inBoard(p.x,p.y) || board[p.x][p.y] != EMPTY) return false;

            if (gameMode == GameMode.PVE){
                // PVE：用 playerTurn 区分当前是否轮到玩家
                if (color == BLACK && !playerTurn) return false;
                if (color == WHITE &&  playerTurn) return false;
            }else{
                // PVP：严格按 currentColor
                if (color != currentColor) return false;
            }

            board[p.x][p.y] = color;
            moves.add(new Point(p));
            turnStamp++;                 // 成功提交才推进版本
            return true;
        }
    }

    /** AI 提交：在开始思考时带上 expectedStamp，提交前做“版本一致性”校验，防止旧线程脏提交 */
    private boolean tryCommitAIMove(Point p, int color, int expectedStamp){
        if (p == null) return false;
        synchronized (turnLock){
            if (expectedStamp != turnStamp) return false;              // 局面已被新手变更 → 废弃
            if (gameOver || !inBoard(p.x,p.y) || board[p.x][p.y] != EMPTY) return false;

            if (gameMode == GameMode.PVE){
                if (color == WHITE &&  playerTurn) return false;       // 现在又轮到玩家了 → 不该由 AI 落
                if (color == BLACK && !playerTurn) return false;
            }else{
                if (color != currentColor) return false;
            }

            board[p.x][p.y] = color;
            moves.add(new Point(p));
            turnStamp++;
            return true;
        }
    }

    /** Demo 专用提交：无回合限制，但仍原子入盘并推进 turnStamp */
    private boolean tryCommitMoveDemo(Point p, int color){
        if (p == null) return false;
        synchronized (turnLock){
            if (gameOver || !inBoard(p.x,p.y) || board[p.x][p.y] != EMPTY) return false;
            board[p.x][p.y] = color;
            moves.add(new Point(p));
            turnStamp++;
            return true;
        }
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


    // 统一抓取“对手一着可成四”的所有空位（含连续活三与跳活三），并按方向数加权
    private List<Point> collectOpponentLiveThreeEnds(int foe){
        List<Point> ends = new ArrayList<>();
        int[][] dirs={{1,0},{0,1},{1,1},{1,-1}};

        for (int x=0; x<SIZE; x++){
            for (int y=0; y<SIZE; y++){
                if (board[x][y] != EMPTY) continue;

                board[x][y] = foe;

                int dirHit = 0;
                for (int[] d: dirs){
                    int a = countDirPlaced(x,y,d[0],d[1],foe);
                    int b = countDirPlaced(x,y,-d[0],-d[1],foe);
                    int cnt = 1 + a + b;

                    if (cnt == 4){
                        int ex1x = x + (a+1)*d[0], ex1y = y + (a+1)*d[1];
                        int ex2x = x - (b+1)*d[0], ex2y = y - (b+1)*d[1];
                        boolean o1 = inBoard(ex1x,ex1y) && board[ex1x][ex1y] == EMPTY;
                        boolean o2 = inBoard(ex2x,ex2y) && board[ex2x][ex2y] == EMPTY;
                        if (o1 || o2) dirHit++;
                    }
                }

                board[x][y] = EMPTY;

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

            if (showBetaOverlay && betaPV != null && !betaPV.isEmpty()) {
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
        	// 告诉 UI：当前考虑把这个强迫手作为主线
        	updateBetaPVRoot(tm.move, color);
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
    
 // 选一个进攻性最强的“强迫手”
    private ThreatMove bestForcingMove(int color){
        List<ThreatMove> list = enumerateForcingMoves(color, 12);
        ThreatMove best = null;
        int bestSc = Integer.MIN_VALUE;
        for (ThreatMove tm : list){
            int sc = offensivePriority(tm.move, color); // 你已有：更看重四/活三/跳三/二段合体
            if (sc > bestSc){ bestSc = sc; best = tm; }
        }
        return best;
    }
    
    /** 若存在“把我方已有活三一手补成冲/活四”的点，挑最好的一手返回；否则 null */
    private Point preferPromoteOwnLiveThree(int color){
        int[][] dirs = {{1,0},{0,1},{1,1},{1,-1}};
        Point best = null; 
        int bestScore = Integer.MIN_VALUE;

        for (int x=0; x<SIZE; x++){
            for (int y=0; y<SIZE; y++){
                if (board[x][y] != EMPTY) continue;

                for (int[] d : dirs){
                    int a = countDir(x,y,d[0],d[1],color);          // 该空位两侧已有我方连续子数
                    int b = countDir(x,y,-d[0],-d[1],color);
                    if (a + b != 3) continue;                        // 不是“活三”的端点

                    // 活三两端是否都开口（落子前）
                    int ex1x = x + (a+1)*d[0], ex1y = y + (a+1)*d[1];
                    int ex2x = x - (b+1)*d[0], ex2y = y - (b+1)*d[1];
                    boolean open1 = inBoard(ex1x,ex1y) && board[ex1x][ex1y] == EMPTY;
                    boolean open2 = inBoard(ex2x,ex2y) && board[ex2x][ex2y] == EMPTY;
                    if (!(open1 && open2)) continue;                 // 不是“活三”

                    // 这个点一落就会变成“四”（且至少一端开）
                    // （由上面的 open1/open2 可知成立，这里直接评分即可）
                    int forced  = forcedReplyCountAfter(x, y, color);     // 我方顺手能逼出多少必应
                    int immDirs = countImmediateFourDirsAfterPlacing(x,y,color); // 落后“一步成四”的方向数
                    int center  = Math.abs(x - SIZE/2) + Math.abs(y - SIZE/2);

                    int sc = 2_000_000               // 补四优先的大权重
                           + 60_000 * immDirs
                           + 30_000 * forced
                           - 8 * center;

                    if (sc > bestScore){ bestScore = sc; best = new Point(x,y); }
                }
            }
        }
        return best;
    }

    
 // 活三闸门：若对手存在“必赢活三/冲四”，必须堵；否则尽量以攻代守（已pass)
 // 活三闸门（细分版）：
 // - 若存在对手“真活三/跳活三”的压力 → 仍然严格优先堵；
 // - 若只有“死三可升级成冲四”的软威胁 → 尝试优先进攻（我方补四或可证明的强迫链）；不行再堵。
 // - 优先抢先手把“己方活三→活四”，仅当不安全时才去堵
 // 活三闸门（强化版）：若对手存在“活三/一步成四”压力，则：
 // 1) 我方若有“本手一做就成四”的手，并且忽略对手活三不至于立刻必败 → 先做“成四”。
 // 2) 否则，必须先堵（优先中间杀点/多堵/顺势造势的那个）。
 private Point decideLiveThreeHandling(int myColor){
     final int foe = opponentOf(myColor);

     // 统一必堵集：对手“一步成四” + 活三端点（含跳活三中间杀点）
     Map<Point,Integer> mustBlocks = collectMustBlocksFourOrLiveThree(foe);
     if (mustBlocks.isEmpty()) return null;              // 没有活三/冲四压力 → 不由此决策

     // 对手立赢直接堵（更上层也会处理，这里再兜底一次）
     Point oppWin = findWinningMove(foe);
     if (oppWin != null) return pickBestLiveThreeBlocker(mustBlocks, myColor);

     // —— 我方“就地升级为四”的最优点（把自己的活三做成活四/冲四）
     Point myUp4 = bestLiveFourUpgrade(myColor);
     if (myUp4 != null){
         // 只要“无视对手活三而先下 myUp4”不会在短线内必败，就优先成四
         if (!losesIfIgnoreOpponentLiveThree(myColor, myUp4)){
             return myUp4; // 强攻优先：做四 > 堵对手活三
         }
     }

     // —— 如果没有直接升四的点，再考虑我方最强的强迫手（活四/冲四/双活三）
     ThreatMove myBest = bestForcingMove(myColor);
     if (myBest != null){
         if (!losesIfIgnoreOpponentLiveThree(myColor, myBest.move)){
             return myBest.move; // 允许强攻（安全前提下）
         }
     }

     // —— 否则：必须先堵（选“多堵+中间杀点+顺手造势最好”的那个）
     return pickBestLiveThreeBlocker(mustBlocks, myColor);
 }



    /**
     * 忽视对手活三而强攻 attackMove：是否会在短线内必败？
     * 检验流程（极轻量）：
     *   我方落 attack → 对手在其任一“一步成四”点落子 →
     *   我方选最优堵点（或立赢）→ 检查对手是否出现立赢或强迫手链成立。
     */
    private boolean losesIfIgnoreOpponentLiveThree(int myColor, Point attackMove){
        final int foe = opponentOf(myColor);

        board[attackMove.x][attackMove.y] = myColor;

        // 对手立赢直接判负
        if (findWinningMove(foe) != null) { board[attackMove.x][attackMove.y] = EMPTY; return true; }

        Map<Point,Integer> oppImm = collectImmediateFourCellsFullBoard(foe);
        boolean losing = false;

        // 遍历对手的每一个“一步成四”应手
        for (Point o : oppImm.keySet()){
            if (board[o.x][o.y] != EMPTY) continue;
            board[o.x][o.y] = foe;

            // 我方若能立赢，则不算必败
            Point mw = findWinningMove(myColor);
            if (mw != null) { board[o.x][o.y] = EMPTY; losing = false; break; }

            // 否则找最好的堵点（或顺手造势最强的堵点）
            Map<Point,Integer> myMustBlocks = collectImmediateFourCellsFullBoard(myColor);
            Point myBlock = pickBestLiveThreeBlocker(myMustBlocks, myColor);

            if (myBlock != null) board[myBlock.x][myBlock.y] = myColor;

            // 对手是否已经出现“立赢”或“强迫链成立”
            boolean mate = false;
            Point oppWin = findWinningMove(foe);
            if (oppWin != null) mate = true;
            else {
                ThreatMove oppBest = bestForcingMove(foe);
                if (oppBest != null) {
                    TssParams P = tssParamsForDifficulty();
                    // 以对手为攻击方做一层 TSS 检验
                    mate = tssDfs(foe, 1, P, oppBest.replies);
                }
            }

            if (myBlock != null) board[myBlock.x][myBlock.y] = EMPTY;
            board[o.x][o.y] = EMPTY;

            if (mate) { losing = true; break; }
        }

        board[attackMove.x][attackMove.y] = EMPTY;
        return losing;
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
    
    /** 两步分叉计划：先下一手 prep，使下一手 finish 能产生 ≥2 个必应点（冲四/双活三） */
    private static final class ForkPlan {
        final Point prep, finish;           // 预备手、完成双威胁的手
        final int replies;                  // finish 后对手必应点数（去重）
        final int score;                    // 计划评分（越大越好）
        ForkPlan(Point p, Point f, int r, int s){ prep=p; finish=f; replies=r; score=s; }
    }

    /** 评估：在 p 落子后，我方能否“下一手”做出双威胁（≥2 必应）；返回最优计划 */
    private ForkPlan findTwoStepDoubleThreatPlan(int color, int cap) {
        List<Point> cand = genCandidates();
        if (cand.isEmpty()) return null;
        int limit = Math.min(cap, cand.size());

        ForkPlan best = null;
        for (int i=0; i<limit; i++) {
            Point prep = cand.get(i);
            if (board[prep.x][prep.y] != EMPTY) continue;
            if (isWorthlessDeadFourExtension(prep.x, prep.y, color)) continue;

            // 预落 prep
            board[prep.x][prep.y] = color;

            // 预防：对手是否立赢？若是则放弃这条方案
            if (findWinningMove(opponentOf(color)) != null) { board[prep.x][prep.y] = EMPTY; continue; }

            // 在 prep 后，枚举“强迫手”（finish），看是否形成 ≥2 必应
            ThreatMove bestForcing = null;
            List<ThreatMove> forcing = enumerateForcingMoves(color, 10);
            for (ThreatMove tm : forcing) {
                // finish 后的必应点数（去重）
                LinkedHashSet<String> uniq = new LinkedHashSet<>();
                for (Point q : tm.replies) uniq.add(q.x + "#" + q.y);
                int forced = uniq.size();
                if (forced >= 2) {
                    // 计划评分：优先 forced 多，其次看 finish 的进攻强度，再给 prep 一点协同分
                    int sc = 6000*forced + 5*offensivePriority(tm.move, color)
                             + 2*safeOffensivePriority(prep, color)
                             - 6*(Math.abs(prep.x-SIZE/2)+Math.abs(prep.y-SIZE/2));
                    if (bestForcing == null || sc > offensivePriority(bestForcing.move, color)) bestForcing = tm;
                    // 用 sc 记总评分
                    if (best == null || sc > best.score) best = new ForkPlan(new Point(prep), new Point(tm.move), forced, sc);
                }
            }
            board[prep.x][prep.y] = EMPTY;
        }
        return best;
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
    
    /** 选一个“我方一手即可形成活四/冲四”的最佳点（优先就地把活三升级为四） */
    private Point bestLiveFourUpgrade(int myColor){
        List<Point> cand = genCandidates();
        Point best = null;
        int bestScore = Integer.MIN_VALUE / 4;
        for (Point p : cand){
            if (board[p.x][p.y] != EMPTY) continue;

            board[p.x][p.y] = myColor;
            ThreatInfo ti = analyzeThreatCreatedAt(p.x, p.y, myColor);
            board[p.x][p.y] = EMPTY;

            // 只要本手能产生“至少一端开放的四”（活四/冲四），就视为“把活三升级为四”或直接强迫手
            if (ti.fourEnds >= 1){
                // 评分：更靠中、更四端多、更有后续进攻潜力更好
                int center = Math.abs(p.x - SIZE/2) + Math.abs(p.y - SIZE/2);
                int s = 200_000 * ti.fourEnds
                        + safeOffensivePriority(p, myColor)
                        - 6_000 * center;
                if (s > bestScore){ bestScore = s; best = p; }
            }
        }
        return best;
    }
    
 // --- 区分对手威胁来源：由“活三”产生的成四端点 vs 由“死三”产生的成四端点，以及一步成五 ---
    private static class OppThreats {
        final ArrayList<Point> win5Cells = new ArrayList<>();  // 对手下一手在这些点“立刻成五”（极急）
        final ArrayList<Point> live3Ends = new ArrayList<>();  // 对手下一手在这些点“成四且两端开”（来自活三）
        final ArrayList<Point> dead3Ends = new ArrayList<>();  // 对手下一手在这些点“成四但仅一端开”（来自死三）
        boolean hasAny() { return !win5Cells.isEmpty() || !live3Ends.isEmpty() || !dead3Ends.isEmpty(); }
    }

    // —— 在一组候选“堵点”里，选一个最优的：多堵 + 堵后我方顺势造势（与现有评分兼容）
    private Point bestDefenceBySynergy(List<Point> cands, int myColor){
        if (cands == null || cands.isEmpty()) return null;
        Map<String,Integer> freq = new HashMap<>();
        Map<String,Point> ref = new HashMap<>();
        for (Point p : cands){
            String k = p.x + "#" + p.y;
            freq.put(k, freq.getOrDefault(k,0) + 1);
            ref.put(k, p);
        }
        Point best = null; int bestScore = Integer.MIN_VALUE;
        for (Map.Entry<String,Integer> e : freq.entrySet()){
            Point c = ref.get(e.getKey());
            int base = 800 * Math.max(1, e.getValue()); // 一点多堵显著优先
            int sc = base + scoreDefenceMoveWithSynergy(c, myColor);
            if (sc > bestScore){ bestScore = sc; best = c; }
        }
        return best;
    }

    // —— 进攻优先级：衡量一个候选强攻点的即时威胁能力（含“合体/分叉”规模）
    private int offensivePriority(Point p, int myColor){
        if (p == null || board[p.x][p.y] != EMPTY) return Integer.MIN_VALUE/4;

        // 暂落
        board[p.x][p.y] = myColor;
        ThreatInfo ti = analyzeThreatCreatedAt(p.x, p.y, myColor);
        int immFourEnds = ti.fourEnds;       // ≥1：至少冲四/活四
        int live3Count  = ti.liveThreeCount; // 连续活三条数

        // 估算“下一手一着可四”的落点规模（fork-ish），仅在邻近候选粗评可
        int forkish = 0;
        List<Point> nb = genCandidates();
        int L = Math.min(12, nb.size());
        for (int i=0; i<L; i++){
            Point q = nb.get(i);
            if (board[q.x][q.y] == EMPTY) forkish += countImmediateFourDirsAfterPlacing(q.x, q.y, myColor);
        }

        board[p.x][p.y] = EMPTY;

        int center = Math.abs(p.x - SIZE/2) + Math.abs(p.y - SIZE/2);

        int score =   3000 * (immFourEnds > 0 ? 1 : 0)
                    + 1200 * (live3Count  >= 2 ? 1 : 0)
                    +  700 * (live3Count  == 1 ? 1 : 0)
                    +  160 * forkish
                    -   10 * center;

        // —— 关键门槛：避免“只做单活三但无分叉”的低效进攻
        if (immFourEnds == 0 && live3Count == 1 && forkish < 2) {
            score -= 800; // 强降权：这种“ox(空位)xx”式补子一般效率低
        }
        return score;
    }


    // ============= Live-3 Gate Utilities (v11TSS 强化防守) =============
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
    
    /** 该步是否是强迫手：立赢/活四/冲四/双活三 */
    private boolean isStrongForcingMove(Point p, int color){
        if (p == null || !inBoard(p.x, p.y) || board[p.x][p.y] != EMPTY) return false;
        board[p.x][p.y] = color;
        boolean win = checkWin(p.x, p.y, color);
        ThreatInfo ti = analyzeThreatCreatedAt(p.x, p.y, color);
        board[p.x][p.y] = EMPTY;
        return win || ti.fourEnds >= 1 || ti.liveThreeCount >= 2;
    }

    private boolean hasMyLiveThreeOrDeadFour(int color) {
        List<Point> cand = genCandidates();
        if (cand.isEmpty()) cand = Collections.singletonList(new Point(SIZE/2, SIZE/2));

        for (Point p : cand) {
            if (board[p.x][p.y] != EMPTY) continue;
            board[p.x][p.y] = color;

            boolean dead4 = false;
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
            boolean jump3 = false;
            if (!live3 && !dead4) {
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

    private Map<Point, Integer> collectOpponentImmediateFourCells(int opponentColor) {
        Map<Point, Integer> map = new HashMap<>();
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
    
 // 全盘扫描：收集 color 在任一空位下一手即可“成四”(活四或冲四)的点，按命中的方向数加权
    private Map<Point,Integer> collectImmediateFourCellsFullBoard(int color) {
        Map<Point,Integer> map = new HashMap<>();
        int[][] dirs = {{1,0},{0,1},{1,1},{1,-1}};
        for (int x=0; x<SIZE; x++) for (int y=0; y<SIZE; y++) {
            if (board[x][y] != EMPTY) continue;
            int dirHit = 0;
            for (int[] d : dirs) {
                int a = countDirPlaced(x,y,d[0],d[1],color);
                int b = countDirPlaced(x,y,-d[0],-d[1],color);
                int cnt = 1 + a + b;
                if (cnt == 4) {
                    int ex1x = x + (a+1)*d[0], ex1y = y + (a+1)*d[1];
                    int ex2x = x - (b+1)*d[0], ex2y = y - (b+1)*d[1];
                    boolean o1 = inBoard(ex1x,ex1y) && board[ex1x][ex1y] == EMPTY;
                    boolean o2 = inBoard(ex2x,ex2y) && board[ex2x][ex2y] == EMPTY;
                    if (o1 || o2) dirHit++;
                }
            }
            if (dirHit > 0) map.merge(new Point(x,y), dirHit, Integer::sum);
        }
        return map;
    }
    
    /** 以“端点为锚”的活三扫描 + 跳三中间杀点；返回点位→权重（命中方向数或杀点加权） */
    /** * 修复版：扫描全盘，收集对手所有的“活三”两端的必堵点。
     * 逻辑：遍历所有对手棋子，只检查作为“线段头部”的情况，避免重复和漏算。
     */
    private Map<Point, Integer> collectOpponentLiveThreeMustBlocksFullBoard(int foe) {
        Map<Point, Integer> map = new HashMap<>();
        int[][] dirs = {{1,0}, {0,1}, {1,1}, {1,-1}}; // 4个方向

        for (int r = 0; r < SIZE; r++) {
            for (int c = 0; c < SIZE; c++) {
                
                for (int[] d : dirs) {
                    // 我们只关心“4格窗口”内的结构，不再检查第5格或第6格
                    // 预判边界：r + 3*dx
                    int endR = r + 3 * d[0];
                    int endC = c + 3 * d[1];
                    
                    if (inBoard(endR, endC)) {
                        int p0 = board[r][c];
                        int p1 = board[r + d[0]][c + d[1]];
                        int p2 = board[r + 2*d[0]][c + 2*d[1]];
                        int p3 = board[endR][endC];

                        // --- 模式 1：跳冲四 A ("F . F F") ---
                        // [关键修复]：不需要管 p0 左边或 p3 右边是什么，只要填上 p1 就是四连
                        if (p0 == foe && p1 == EMPTY && p2 == foe && p3 == foe) {
                            // 中间 p1 是绝杀点/必防点
                            map.merge(new Point(r+d[0], c+d[1]), 30, Integer::sum);
                        }

                        // --- 模式 2：跳冲四 B ("F F . F") ---
                        if (p0 == foe && p1 == foe && p2 == EMPTY && p3 == foe) {
                            // 中间 p2 是绝杀点/必防点
                            map.merge(new Point(r+2*d[0], c+2*d[1]), 30, Integer::sum);
                        }

                        // --- 模式 3：连冲四 A (". F F F") ---
                        // 只要 p0 是空的，填上它就是四连
                        if (p0 == EMPTY && p1 == foe && p2 == foe && p3 == foe) {
                            map.merge(new Point(r, c), 25, Integer::sum);
                        }

                        // --- 模式 4：连冲四 B ("F F F .") ---
                        // 只要 p3 是空的，填上它就是四连
                        if (p0 == foe && p1 == foe && p2 == foe && p3 == EMPTY) {
                            map.merge(new Point(endR, endC), 25, Integer::sum);
                        }
                    }
                }
            }
        }
        return map;
    }

    // 辅助简写，防止代码太长
    private boolean isPiece(int x, int y, int c) { return inBoard(x,y) && board[x][y] == c; }
    // 注意：你原来的 isEmpty 是 private boolean isEmpty(int x, int y) { return inBoard(x, y) && board[x][y] == EMPTY; } 
    // 如果没有这个辅助函数，请务必确认调用的是这一逻辑。

    /** 把“一着成四”与“活三端点”统一成必堵集（方向命中数做简单累加） */
    private Map<Point,Integer> collectMustBlocksFourOrLiveThree(int foe){
        Map<Point,Integer> m = collectImmediateFourCellsFullBoard(foe); // 原有：冲四/活四点
        Map<Point,Integer> l3 = collectOpponentLiveThreeMustBlocksFullBoard(foe); // 新增：活三端点
        for (Map.Entry<Point,Integer> e : l3.entrySet()){
            m.merge(e.getKey(), e.getValue(), Integer::sum);
        }
        return m;
    }


    private int scoreDefenceMoveWithSynergy(Point c, int myColor) {
        int foe = (myColor == BLACK ? WHITE : BLACK);

        Map<Point,Integer> before = collectMustBlocksFourOrLiveThree(foe);
        int beforeCount = before.size();

        board[c.x][c.y] = myColor;

        Map<Point,Integer> after = collectMustBlocksFourOrLiveThree(foe);
        int afterCount = after.size();

        // 我方“一着成四”的总规模（保持与原逻辑一致）
        int myImmediateFours = 0;
        int[][] dirs = {{1,0},{0,1},{1,1},{1,-1}};
        for (int[] ignored : dirs) {
            List<Point> candQ = genCandidates();
            for (Point q : candQ) {
                if (board[q.x][q.y] != EMPTY) continue;
                myImmediateFours += countImmediateFourDirsAfterPlacing(q.x, q.y, myColor);
            }
            break;
        }
        boolean myLive3OrJump3 = hasMyLiveThreeOrDeadFour(myColor);

        // ★ 新增：以 c 为锚点，观测“下一手我能否把活二升级为活三/冲四”的潜力（VC2 分）
        int u2ScoreHere = scoreOpenTwoPotentialAround(c.x, c.y, myColor, /*alreadyPlaced*/true);

        board[c.x][c.y] = EMPTY;

        int reduce = Math.max(0, beforeCount - afterCount);
        int centerDist = Math.abs(c.x - SIZE/2) + Math.abs(c.y - SIZE/2);

        // 原有协同 + 新增 VC2 潜力
        int score = 200 * reduce
                +  80 * myImmediateFours
                +  60 * (myLive3OrJump3 ? 1 : 0)
                +  u2ScoreHere                      // ★ 新增
                -  10 * centerDist;
        return score;
    }

 // 让“能反击的堵点”自然胜出：先保证真能封住，再看是否顺手做出 open3/open4 或双活三苗头
    private Point pickBestLiveThreeBlocker(Map<Point,Integer> mustBlocks, int me){
        int foe = opponentOf(me);
        Point best = null;
        int bestScore = Integer.MIN_VALUE / 4;

        for (Point p : mustBlocks.keySet()){
            int s = 0;

            // 1) 是“必须堵”→ 该权值保持绝对优势，确保不会漏堵
            s += mustBlocks.getOrDefault(p, 1) * 1_000_000;

            // 2) 堵住还能顺手“起势”的显式奖励（防中带攻）
            if (createsOpenThreeOrFour(p.x, p.y, me))   s += 220_000;
            if (createsDoubleLiveThreeProto(p.x,p.y,me)) s += 200_000;

            // 3) 最后用你现有的快速估值兜底比较（缩放避免盖过 1) 的强制性）
            s += quickEvalAfterPlacing(p, me) / 10;

            if (s > bestScore){ bestScore = s; best = p; }
        }
        return best;
    }


    /** 轻量 AND-OR 搜索：进攻方必须连续打出“强迫手”；防守方只试“必应点”。 */
    private boolean tssDfs(int atkColor, int ply, TssParams P, List<Point> defenderForcedReplies){
        if (System.nanoTime() >= aiDeadlineNanos) return false;
        if (aiAbort) return false;
        if (tssNodeUsed++ > P.nodeBudget) return false;

        int defColor = opponentOf(atkColor);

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
                ok = false;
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
            if (!ok) return false;
        }
        return true;
    }
    
 // NEW: 严格 TSS（每步都补全‘最新必应集’）
    private boolean tssDfs_strict(int atkColor, int ply, TssParams P, List<Point> defenderForcedReplies){
        if (System.nanoTime() >= aiDeadlineNanos || aiAbort) return false;
        if (tssNodeUsed++ > P.nodeBudget) return false;

        int defColor = opponentOf(atkColor);
        // 无应点 ⇒ 证明到此成立
        if (defenderForcedReplies == null || defenderForcedReplies.isEmpty()) return true;

        // 只试前若干个最关键应点
        int tries = Math.min(P.maxReplies, defenderForcedReplies.size());
        for (int i = 0; i < tries; i++){
            Point d = defenderForcedReplies.get(i);
            if (board[d.x][d.y] != EMPTY) continue;
            board[d.x][d.y] = defColor;

            boolean ok = false;
            if (ply < P.maxPly){
                // 关键：并入“最新必应集”（避免丢新出现的活三/冲四）
                Map<Point,Integer> newest = collectMustBlocksFourOrLiveThree(atkColor);
                List<Point> merged = new ArrayList<>(newest.keySet());

                List<ThreatMove> forcing = enumerateForcingMoves(atkColor, P.maxForcingMoves);
                for (ThreatMove tm : forcing){
                    board[tm.move.x][tm.move.y] = atkColor;
                    boolean winNow = checkWin(tm.move.x, tm.move.y, atkColor);
                    List<Point> nxt = tm.replies.isEmpty() ? merged : mergeForced(merged, tm.replies);
                    ok = winNow || tssDfs_strict(atkColor, ply+1, P, nxt);
                    board[tm.move.x][tm.move.y] = EMPTY;
                    if (ok) break;
                }
            }
            board[d.x][d.y] = EMPTY;
            if (!ok) return false; // 存在一道防线可挡 ⇒ 证明失败
        }
        return true;
    }
    
    private static List<Point> mergeForced(List<Point> a, List<Point> b){
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        ArrayList<Point> out = new ArrayList<>();
        for (Point p : (a==null?Collections.<Point>emptyList():a)){ String k=p.x+"#"+p.y; if(seen.add(k)) out.add(new Point(p)); }
        for (Point p : (b==null?Collections.<Point>emptyList():b)){ String k=p.x+"#"+p.y; if(seen.add(k)) out.add(new Point(p)); }
        return out;
    }

    
 // 证明链入口（只走强迫手/必应手），能证成就返回首手，否则 null
    private Point proveVCFOrVCT(int atkColor, int maxPly, int replyCap){
        TssParams P = new TssParams(maxPly, /*nodeBudget*/ 16000, /*maxReplies*/ replyCap, /*maxForcing*/ 20);
        // 只在“对手有活三/我方有较强威胁”时调用，避免无意义开销
        List<ThreatMove> forcing = enumerateForcingMoves(atkColor, /*cap*/ 18);
        for (ThreatMove tm : forcing){
            board[tm.move.x][tm.move.y] = atkColor;
            boolean win = checkWin(tm.move.x, tm.move.y, atkColor) || tssDfs_strict(atkColor, 1, P, tm.replies);
            board[tm.move.x][tm.move.y] = EMPTY;
            if (win) return tm.move; // 证明成立：拿这步
        }
        return null;
    }


    // ===== main =====
    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new GomokuGUIadvanced_v12JS1().setVisible(true));
    }

    // =========================
    // ===== JS 引擎核心 =======
    // =========================
    /**
     * 语义直译自 ai-worker.js，并加入：
     * - 时间截止/中止检查（与外部 AI 截止一致）
     * - 实时 PV 推送（根层 alpha 改善时回调 setBetaPV）
     * - 修正 JS 原始小笔误：候选入队时跳过占用格（原写成 tmp.score.set）
     */
    static final class JsCore {

        // ---- 与 JS 同构的内部节点 ----
        static final int SIZE = 15;
        static final int[][] MOVES = { {-1,-1}, {-1,0}, {0,-1}, {-1,1} };
        static final int[] COE = {-2, 1};
        static final long[] SCORES = {0L, 1L, 10L, 2000L, 4000L, 100_000_000_000L};

        static final class Cell {
            final int r,c;
            int set=0;        // 0空；1=我；2=对
            long score=0;
            final int[][] info = new int[4][4]; // [dir][cnt_foe, cnt_me, activeLen, sideCoeff]
            Cell(int r,int c){ this.r=r; this.c=c; }
        }

        // 状态
        String color = "white";
        String otc   = "black";
        int depth = 5;
        int[] totry = {12,8};

        long sum = 0;
        int setNum = 0;

        final Cell[][] map = new Cell[SIZE][SIZE];
        final ArrayList<Cell> scorequeue = new ArrayList<>();

        final byte[] boardBuf = new byte[SIZE*SIZE];
        String bufToString(){ return new String(boardBuf, java.nio.charset.StandardCharsets.ISO_8859_1); }

        final HashMap<String, Long> cache = new HashMap<>(1<<20);

        // PV 路径映射：posKey -> (best r,c)
        final HashMap<String, int[]> pvNext = new HashMap<>();

        // 截止/中止
        volatile long deadlineNanos = Long.MAX_VALUE;
        java.util.function.Supplier<Boolean> abortFlag = ()->false;

        // PV 回调
        final java.util.function.Consumer<List<Point>> pvCallback;
        JsCore(java.util.function.Consumer<List<Point>> cb){ this.pvCallback = cb; }

        // 构造：棋盘初始化
        {
            for (int r=0;r<SIZE;r++){
                for (int c=0;c<SIZE;c++){
                    Cell cell = new Cell(r,c);
                    map[r][c]=cell;
                    scorequeue.add(cell);
                }
            }
        }

        // 接口
        void ini(String mode, String color){
            this.color = color.equalsIgnoreCase("black")? "black":"white";
            this.otc   = this.color.equals("black")? "white":"black";
            switch (mode) {
                case "test": /* 故意落入 novice 与原 JS 一致 */ // fallthrough
                case "novice": depth=3; totry = new int[]{30,30}; break;
                case "medium": depth=5; totry = new int[]{12,8}; break;
                case "expert": depth=7; totry = new int[]{10,10}; break;
                default:      depth=5; totry = new int[]{12,8};
            }
            clearAll();
            scorequeue.sort(this::sortMove);
            pvNext.clear();
            cache.clear();
        }
        void setDeadline(long nanos, java.util.function.Supplier<Boolean> abort){ this.deadlineNanos = nanos; this.abortFlag = (abort==null?()->false:abort); }

        void watch(int r, int c, String color){
            updateMap(r,c,color);
            if(color.equals("remove")) this.setNum--;
            else this.setNum++;
            scorequeue.sort(this::sortMove);
        }

        Point move(){
            cache.clear(); pvNext.clear();

            // 取前 20 候选（JS 固定 20）
            ArrayList<Cell> top20 = new ArrayList<>();
            int take=Math.min(20, scorequeue.size());
            for (int i=0;i<take;i++){
                Cell t = scorequeue.get(i);
                if (t.set!=0) continue; // 修正 JS 小笔误
                top20.add(t);
            }
            if (top20.isEmpty()){
                int m = SIZE/2;
                simulate(m, m, 1); setNum++;
                return new Point(m,m);
            }

            long alpha = Long.MIN_VALUE/4, beta = Long.MAX_VALUE/4, b = beta;

            int idx = 0;                          // 从 0 开始
            Cell first = top20.get(idx++);        // 先取分最高的
            // 根位置 key（供 PV 跟踪）
            String rootKey = bufToString();

            long score = -nega(first.c, first.r, depth, -b, -alpha); // 注意 JS 用 [c,r]
            desimulate(first.r, first.c, depth%2);
            Point best = new Point(first.r, first.c);
            if (score > alpha){
                alpha = score;
                pvNext.put(rootKey, new int[]{best.x, best.y});
                pushPV(best, 6); // 实时推送 PV
            }
            b = alpha + 1;

            while (idx < top20.size()){
                if (System.nanoTime() >= deadlineNanos || abortFlag.get()) break;
                Cell cand = top20.get(idx++);
                score = -nega(cand.c, cand.r, depth, -b, -alpha);
                desimulate(cand.r, cand.c, depth%2);
                if (alpha < score && score < beta){
                    score = -nega(cand.c, cand.r, depth, -beta, -alpha);
                    desimulate(cand.r, cand.c, depth%2);
                }
                if (score > alpha){
                    alpha = score;
                    best = new Point(cand.r, cand.c);
                    pvNext.put(rootKey, new int[]{best.x, best.y});
                    pushPV(best, 6);
                }
                b = alpha + 1;
            }

            simulate(best.x, best.y, 1); setNum++;
            return best;
        }
        
     // 统计当前 5 连窗口两端是否空（0~2）
     // 窗口定义：起点 (x,y)，方向 i，格子为 (x,y), (x-dx,y-dy) ... 共5格
     private int windowOpenCount(int x, int y, int dir) {
         int dx = MOVES[dir][0], dy = MOVES[dir][1];
         int ox1 = x + dx, oy1 = y + dy;           // 窗口一端外侧
         int ox2 = x - dx*5, oy2 = y - dy*5;       // 窗口另一端外侧
         int open = 0;
         if (ox1>=0 && oy1>=0 && oy1<SIZE && ox1<SIZE && map[ox1][oy1].set==0) open++;
         if (ox2>=0 && oy2>=0 && oy2<SIZE && ox2<SIZE && map[ox2][oy2].set==0) open++;
         return open;
     }

     // 动态侧权：对手越“开阔”越危险；死三直接给 0（让引擎少管它）
     private int sideCoeffWeighted(int num, int open) {
         if (num==1) {            // 我方
             if (open>=2) return +2;
             if (open==1) return +1;
             return 0;
         } else {                 // 对手
             if (open>=2) return -2;
             if (open==1) return 0;
             return 0;            // 死三不给负分（不促使我去堵）
         }
     }


        // —— 内部实现 —— //
        private void pushPV(Point first, int maxLen){
            if (pvCallback == null) return;
            ArrayList<Point> pv = new ArrayList<>();
            pv.add(new Point(first));
            // 进入第一步后的局面
            simulate(first.x, first.y, 1);
            String key = bufToString();
            int ply = 1;
            int curNum = 0; // 下一手为对手（与 nega 的 num=depth%2 对齐）

            while (pv.size()<maxLen) {
                int[] nxt = pvNext.get(key);
                if (nxt == null) break;
                Point m = new Point(nxt[0], nxt[1]);
                pv.add(new Point(m));
                simulate(m.x, m.y, curNum);
                key = bufToString();
                curNum = 1 - curNum;
                ply++;
            }
            // 回滚
            for (int i=pv.size()-1;i>=0;i--){
                Point q = pv.get(i);
                desimulate(q.x, q.y, (i==0)?1:((i%2==1)?0:1)); // 反向 num 仅影响 setNum，不影响撤回评分
            }
            pvCallback.accept(pv);
        }

        private void clearAll(){
            sum = 0; setNum=0;
            Arrays.fill(boardBuf, (byte)0);
            for (int r=0;r<SIZE;r++){
                for (int c=0;c<SIZE;c++){
                    Cell t = map[r][c];
                    t.set=0; t.score=0;
                    for (int d=0;d<4;d++) Arrays.fill(t.info[d], 0);
                }
            }
        }

        private void updateMap(int r, int c, String color){
            boolean remove = color.equals("remove");
            int num;
            if (!remove){
                num = color.equals(this.color) ? 1 : 0;
            }else{
                num = map[r][c].set - 1;
            }
            _updateMap(r,c,num,remove);
        }

        private void _updateMap(int r,int c,int num, boolean remove){
            int i=4,x,y,step,tmp,xx,yy, e, open;
            long s, changes=0;
            if (!remove){
                boardBuf[r*SIZE+c] = (byte)(num+2);
                map[r][c].set = num+1;
                while(i-- > 0){
                    x=r; y=c; step=5;
                    while(step-- > 0 && x>=0 && y>=0 && y<SIZE){
                        xx = x - MOVES[i][0]*4;
                        yy = y - MOVES[i][1]*4;
                        if (xx>=SIZE || yy<0 || yy>=SIZE){
                            x += MOVES[i][0]; y += MOVES[i][1];
                            continue;
                        }
                        int[] cur = map[x][y].info[i];
                        if (cur[2] > 0){
                            tmp=5; xx=x; yy=y; s=SCORES[cur[2]];
                            changes -= s*cur[3];
                            while(tmp-- > 0){
                                map[xx][yy].score -= s;
                                xx -= MOVES[i][0]; yy -= MOVES[i][1];
                            }
                        }
                        cur[num]++;
                        if (cur[1-num] > 0){
                            cur[2]=0;
                        }else{
                        	cur[2]=cur[num];
                        	open = windowOpenCount(x,y,i);
                        	cur[3]=sideCoeffWeighted(num, open);
                            s=SCORES[cur[2]];
                            tmp=5; xx=x; yy=y;
                            changes += s*cur[3];
                            while(tmp-- > 0){
                                map[xx][yy].score += s;
                                xx -= MOVES[i][0]; yy -= MOVES[i][1];
                            }
                        }
                        x += MOVES[i][0]; y += MOVES[i][1];
                    }
                }
            }else{
                boardBuf[r*SIZE+c]=0;
                map[r][c].set=0;
                while(i-- > 0){
                    x=r; y=c; step=5;
                    while(step-- > 0 && x>=0 && y>=0 && y<SIZE){
                        xx = x - MOVES[i][0]*4;
                        yy = y - MOVES[i][1]*4;
                        if (xx>=SIZE || yy<0 || yy>=SIZE){
                            x += MOVES[i][0]; y += MOVES[i][1];
                            continue;
                        }
                        int[] cur = map[x][y].info[i];
                        int sc=0;
                        cur[num]--;
                        if (cur[2] > 0){
                            tmp=5; xx=x; yy=y; s=SCORES[cur[2]];
                            changes -= s*cur[3];
                            while(tmp-- > 0){
                                map[xx][yy].score -= s;
                                xx -= MOVES[i][0]; yy -= MOVES[i][1];
                            }
                            cur[2]--;
                            if (cur[num] > 0) sc=1;
                        }else if (cur[1-num]>0 && cur[num]==0){
                            sc=-1;
                        }
                        if (sc==1){
                            tmp=5; s=SCORES[cur[2]]; xx=x; yy=y;
                            changes += s*cur[3];
                            cur[3] = sideCoeffWeighted(num, windowOpenCount(x,y,i));
                            while(tmp-- > 0){
                                map[xx][yy].score += s;
                                xx -= MOVES[i][0]; yy -= MOVES[i][1];
                            }
                        }else if (sc==-1){
                        	cur[2]=cur[1-num];
                        	cur[3]=sideCoeffWeighted(1-num, windowOpenCount(x,y,i));
                            tmp=5; s=SCORES[cur[2]];
                            xx=x; yy=y;
                            changes += s*cur[3];
                            while(tmp-- > 0){
                                map[xx][yy].score += s;
                                xx -= MOVES[i][0]; yy -= MOVES[i][1];
                            }
                        }
                        x += MOVES[i][0]; y += MOVES[i][1];
                    }
                }
            }
            sum += changes;
        }

        private void simulate(int r,int c,int num){ setNum++; _updateMap(r,c,num,false); }
        private void desimulate(int r,int c,int num){ _updateMap(r,c,num,true); setNum--; }

        private int sortMove(Cell a, Cell b){
            if (a.set!=0 && b.set==0) return 1;
            if (a.set==0 && b.set!=0) return -1;
            return Long.compare(b.score, a.score);
        }

        private long nega(int x, int y, int depth, long alpha, long beta){
            int num = depth % 2; // 该层执子（0=对手,1=我）（与 JS 保持）
            simulate(y, x, num); // 注意入参顺序 (c,r) → simulate(row,col)

            // 节点 key（当前局面）
            String nodeKey = bufToString();

            Long probe = cache.get(nodeKey);
            if (probe != null) return probe;

            if (System.nanoTime() >= deadlineNanos || abortFlag.get()){
                return sum; // 时间截止：作静态评估（JS 直接返回 sum）
            }

            if (Math.abs(sum) >= 10_000_000L) {
                return Long.MIN_VALUE/4; // 极值近似
            }
            if (setNum == SIZE*SIZE){
                return 0;
            }else if (depth == 0){
                return sum;
            }

            scorequeue.sort(this::sortMove);
            int tryCount = totry[num];
            long b = beta;

            ArrayList<int[]> tmpQ = new ArrayList<>(tryCount);
            for (int i=0,picked=0; i<scorequeue.size() && picked<tryCount; i++){
                Cell t = scorequeue.get(i);
                if (t.set!=0) continue;
                tmpQ.add(new int[]{t.c, t.r});
                picked++;
            }

            // 保存本节点的（供 PV）
            int[] bestChild = null;

            depth -= 1;

            int i = 0;
            int[] last = tmpQ.get(i++);           // 先取分最高的
            int cx = last[0], cy=last[1];

            long score = -nega(cx, cy, depth, -b, -alpha);
            desimulate(cy, cx, depth%2);
            if (score > alpha){
                alpha = score;
                bestChild = new int[]{cy, cx}; // 存 (r,c)
            }
            if (alpha >= beta){
                cache.put(nodeKey, alpha);
                if (bestChild != null) pvNext.put(nodeKey, new int[]{bestChild[0], bestChild[1]});
                return alpha;
            }
            b = alpha + 1;

            while (i < tmpQ.size()){
                if (System.nanoTime() >= deadlineNanos || abortFlag.get()) break;
                int[] pair = tmpQ.get(i++);
                cx = pair[0]; cy=pair[1];
                score = -nega(cx, cy, depth, -b, -alpha);
                desimulate(cy, cx, depth%2);
                if (alpha < score && score < beta){
                    score = -nega(cx, cy, depth, -beta, -alpha);
                    desimulate(cy, cx, depth%2);
                }
                if (score > alpha){
                    alpha = score;
                    bestChild = new int[]{cy, cx};
                }
                if (alpha >= beta){
                    break;
                }
                b = alpha + 1;
            }

            cache.put(nodeKey, alpha);
            if (bestChild != null) pvNext.put(nodeKey, new int[]{bestChild[0], bestChild[1]});
            return alpha;
        }
    }
}//negaMax engine ends, void main is on 2787