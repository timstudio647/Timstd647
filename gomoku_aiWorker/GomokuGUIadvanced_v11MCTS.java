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
import java.util.concurrent.ThreadLocalRandom;

/**
 * Gomoku — 五子棋 v11 (MCTS 版)
 *
 * 关键修复：
 * - 恢复 Beta 按键与主线叠加（显示 MCTS “最常访问路径”PV）
 * - 演示模式可用（PVE 下），并在每步后可显示最近 PV（如果开启 Beta）
 * - 棋盘可扩张：触边自动扩张并整体平移历史坐标
 */
public class GomokuGUIadvanced_v11MCTS extends JFrame {

    // ====== 常量与参数 ======
    static final int EMPTY = 0, BLACK = 1, WHITE = 2;

    // 初始棋盘大小（与老版本一致）
    static final int INIT_SIZE = 15;

    // 触边自动扩张的“安全边距”&每次扩张的圈数（四向等量对称扩张）
    static final int EDGE_MARGIN = 2; // 当落子距离任一边界 < EDGE_MARGIN 时触发扩张
    static final int GROW_ADD = 4;    // 每次扩张上下左右各 +GROW_ADD

    // 右栏统一宽度
    static final int SIDE_W = 200;
    static final Dimension SIDE_BTN = new Dimension(SIDE_W, 42);

    // 模式
    private enum GameMode { PVE, PVP }
    private GameMode gameMode = GameMode.PVE;

    // PVE：玩家是否执黑（默认玩家先手）
    private boolean humanAsBlack = true;

    // PVP：当前轮到谁
    private int currentColor = BLACK;

    // 难度仅影响玩家用时（AI 固定时间预算，见 AI_TIME_SEC）
    private int difficulty = 1; // 0 简单、1 中等、2 困难
    private final int[] PLAYER_TIME_SEC = {Integer.MAX_VALUE, 20, 15};
    private final int AI_TIME_SEC = 8; // AI 每手搜索时长（秒）

    // ====== 状态与数据结构 ======
    private FlexGrid grid;                 // 可扩张网格
    private final List<Point> moves = new ArrayList<>(); // 下棋历史

    private boolean playerTurn = true;     // 仅 PVE 使用：是否轮到玩家
    private boolean gameOver = false;

    // ====== UI ======
    private BoardPanel boardPanel;
    private JLabel status, aiTimerLabel, playerTimerLabel;
    private JButton newBtn, undoBtn, saveBtn, loadBtn, switchBtn, demoBtn, historyBtn, modeBtn, betaBtn;
    private JComboBox<String> diffBox;

    // ====== 计时 ======
    private javax.swing.Timer playerTimer;
    private long playerDeadlineMillis;

    // ====== AI 控制 / Beta 主线 ======
    private volatile boolean aiAbort = false;
    private volatile boolean aiThinking = false;

    // 是否显示 Beta 主线
    private volatile boolean showBetaOverlay = false;
    // 最近一次搜索得到的主线（最多若干手）
    private volatile List<Point> betaPV = Collections.emptyList();

    // 演示模式（AI vs AI）
    private volatile boolean demoMode = false;
    private Thread demoThread;

    // 历史
    private final HistoryManager history = new HistoryManager();

    public GomokuGUIadvanced_v11MCTS() {
        super("Gomoku — 五子棋 v11 MCTS");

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
        betaBtn   = createControlButton("Beta off");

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

        // 事件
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

    // ===== 模式与对局控制 =====
    private void applyModeSettings() {
        boolean isPve = (gameMode == GameMode.PVE);
        diffBox.setEnabled(isPve);
        demoBtn.setEnabled(isPve);
        switchBtn.setEnabled(isPve);
        betaBtn.setEnabled(isPve);
        modeBtn.setText(isPve ? "切换模式：PVE" : "切换模式：PVP");
        updatePlayerTimerLabelForDifficulty();
        updateBetaButtonText();
    }

    private void startNewGameImmediate() {
        stopDemoIfRunning();
        abortAIAndCleanup();
        reset();
    }

    private void toggleModeImmediate() {
        // 若未完局，存历史
        if (!moves.isEmpty() && !gameOver) {
            history.finishAndStore(copyBoard(), "未完局-切换到" + (gameMode==GameMode.PVE?"PVP":"PVE"));
        }
        stopDemoIfRunning();
        abortAIAndCleanup();

        gameMode = (gameMode == GameMode.PVE) ? GameMode.PVP : GameMode.PVE;

        applyModeSettings();
        reset();
    }

    private void abortAIAndCleanup() {
        aiAbort = true;
        try { Thread.sleep(50); } catch (InterruptedException ignored) {}
        aiAbort = false;
        aiThinking = false;
        boardPanel.repaint();
    }

    private void toggleFirst() {
        humanAsBlack = !humanAsBlack;
        JOptionPane.showMessageDialog(this, humanAsBlack ? "玩家先手(黑)" : "电脑先手(白)");
        reset();
    }

    private void reset() {
        grid = new FlexGrid(INIT_SIZE, moves);
        moves.clear();
        gameOver = false;
        aiThinking = false;
        betaPV = Collections.emptyList();   // 清空上次主线

        history.startStopwatch();

        if (gameMode == GameMode.PVE) {
            demoMode = false;
            if (playerTimer != null) playerTimer.stop();

            playerTurn = humanAsBlack;
            currentColor = BLACK;
            status.setText(playerTurn ? "落子：玩家(黑)" : "AI 先手中...");
            if (playerTurn) startPlayerTimer();
            else aiMove();
        } else {
            if (playerTimer != null) playerTimer.stop();
            currentColor = BLACK;
            status.setText("轮到：黑方");
            playerTimerLabel.setText("PVP：无计时");
            aiTimerLabel.setText("AI：已禁用");
            boardPanel.repaint();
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
            history.finishAndStore(copyBoard(), "AI(白)");
            boardPanel.repaint();
            return;
        }
        double s = remain / 1000.0;
        playerTimerLabel.setText(String.format("玩家计时: %.1fs", s));
        playerTimerLabel.setForeground(s <= 5.0 ? Color.RED : new Color(30, 30, 30));
    }

    // ===== 存/读盘 =====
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
            grid = new FlexGrid(INIT_SIZE, moves);
            moves.clear();
            gameOver = false;
            if (gameMode == GameMode.PVE) playerTurn = true;

            boolean isBlack = true;
            while (sc.hasNextInt()) {
                int x = sc.nextInt(), y = sc.nextInt();

                // 反复扩张直到坐标安全
                while (x < EDGE_MARGIN || y < EDGE_MARGIN || x >= grid.N - EDGE_MARGIN || y >= grid.N - EDGE_MARGIN) {
                    int add = grid.ensureMarginAround(x, y, EDGE_MARGIN, GROW_ADD);
                    if (add <= 0) break;
                    x += add; y += add;
                }

                grid.set(x, y, isBlack ? BLACK : WHITE);
                moves.add(new Point(x, y));
                isBlack = !isBlack;
            }
            betaPV = Collections.emptyList();
            if (gameMode == GameMode.PVE) {
                status.setText("落子：玩家(黑)");
                boardPanel.revalidate();
                boardPanel.repaint();
                startPlayerTimer();
            } else {
                currentColor = (moves.size() % 2 == 0) ? BLACK : WHITE;
                status.setText(currentColor == BLACK ? "轮到：黑方" : "轮到：白方");
                boardPanel.revalidate();
                boardPanel.repaint();
            }
        } catch (Exception e) {
            JOptionPane.showMessageDialog(this, "读取失败: " + e.getMessage());
        }
    }

    // ===== 悔棋 =====
    private void undoOne() {
        if (moves.isEmpty()) return;
        if (gameMode == GameMode.PVP) {
            Point last = moves.remove(moves.size() - 1);
            grid.set(last.x, last.y, EMPTY);
            gameOver = false;
            currentColor = (currentColor == BLACK) ? WHITE : BLACK;
            status.setText(currentColor == BLACK ? "轮到：黑方" : "轮到：白方");
            betaPV = Collections.emptyList();
            boardPanel.repaint();
            return;
        }
        int cnt = Math.min(2, moves.size());
        while (cnt-- > 0) {
            Point p = moves.remove(moves.size() - 1);
            grid.set(p.x, p.y, EMPTY);
        }
        gameOver = false;
        playerTurn = true;
        status.setText("落子：玩家(黑)");
        betaPV = Collections.emptyList();
        boardPanel.repaint();
        startPlayerTimer();
    }

    // ===== AI 调用（PVE 白方） =====
    private void aiMove() {
        new Thread(() -> {
            aiThinking = true;
            SwingUtilities.invokeLater(() -> aiTimerLabel.setText("AI: 思考中..."));

            long start = System.currentTimeMillis();

            // 1) 快速强制拍（成5/挡5），否则 2) MCTS
            BestDecision best = computeForcedOrMctsBest(WHITE);

            if (best == null || best.move == null) best = new BestDecision(new Point(grid.N/2, grid.N/2), Collections.emptyList());

            // 中途被打断（新对局/切模式）
            if (aiAbort) {
                aiThinking = false;
                return;
            }

            // 记录 Beta 主线（供叠加显示）
            betaPV = best.pv;

            // 2) 落子前：若触边 -> 扩张并平移坐标
            int add = grid.ensureMarginAround(best.move.x, best.move.y, EDGE_MARGIN, GROW_ADD);
            if (add > 0) {
                best.move.translate(add, add);
                final BestDecision finalBest = best;
                SwingUtilities.invokeLater(() -> {
                    boardPanel.revalidate();
                    boardPanel.repaint();
                });
            }

            grid.set(best.move.x, best.move.y, WHITE);
            moves.add(new Point(best.move));

            boolean win = checkWin(best.move.x, best.move.y, WHITE);
            long used = System.currentTimeMillis() - start;

            aiThinking = false;

            SwingUtilities.invokeLater(() -> {
                aiTimerLabel.setText(String.format("AI: %.2f 秒", used / 1000.0));
                if (win) {
                    gameOver = true;
                    status.setText("电脑胜利");
                    history.finishAndStore(copyBoard(), "AI(白)");
                } else {
                    playerTurn = true;
                    status.setText("落子：玩家(黑)");
                    if (!demoMode) startPlayerTimer();
                }
                boardPanel.repaint();
            });
        }, "AI-White").start();
    }

    // 便于携带“落点 + PV”
    private static class BestDecision {
        final Point move;
        final List<Point> pv;
        BestDecision(Point m, List<Point> pv){ this.move=m; this.pv=pv; }
    }

    // PVE / 演示：某方下子（先做强制拍，再 MCTS，并返回 PV）
    private BestDecision computeForcedOrMctsBest(int color) {
        // 1) 我方一手成5
        Point win = findWinningMove(color);
        if (win != null) return new BestDecision(win, Collections.singletonList(new Point(win)));

        // 2) 挡对手一手成5
        int foe = (color == BLACK) ? WHITE : BLACK;
        Point block = findWinningMove(foe);
        if (block != null) return new BestDecision(block, Collections.singletonList(new Point(block)));

        // 3) MCTS（返回带 PV 的结果）
        int[][] snap = copyBoard();
        MctsEngine engine = new MctsEngine(AI_TIME_SEC * 1000);
        MctsEngine.Best best = engine.bestMoveWithPV(snap, color, new ArrayList<>(moves), 6);
        if (best == null) return null;
        return new BestDecision(best.move, best.pv);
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
        demoThread = new Thread(() -> {
            boolean blackTurn = true;
            history.startStopwatch();
            while (demoMode && !gameOver) {
                if (blackTurn) {
                    BestDecision bm = computeForcedOrMctsBest(BLACK);
                    if (bm == null || bm.move == null) bm = new BestDecision(new Point(grid.N/2, grid.N/2), Collections.emptyList());
                    int add = grid.ensureMarginAround(bm.move.x, bm.move.y, EDGE_MARGIN, GROW_ADD);
                    if (add > 0) { bm.move.translate(add, add); SwingUtilities.invokeLater(boardPanel::revalidate); }
                    grid.set(bm.move.x, bm.move.y, BLACK); moves.add(new Point(bm.move));
                    betaPV = bm.pv; // 若开启 Beta，可看到黑的 PV
                    if (checkWin(bm.move.x,bm.move.y,BLACK)) {
                        gameOver = true;
                        SwingUtilities.invokeLater(() -> {
                            status.setText("演示结束：黑胜");
                            history.finishAndStore(copyBoard(), "黑(AI)");
                            boardPanel.repaint();
                        });
                    } else SwingUtilities.invokeLater(boardPanel::repaint);
                } else {
                    BestDecision wm = computeForcedOrMctsBest(WHITE);
                    if (wm == null || wm.move == null) wm = new BestDecision(new Point(grid.N/2, grid.N/2), Collections.emptyList());
                    int add = grid.ensureMarginAround(wm.move.x, wm.move.y, EDGE_MARGIN, GROW_ADD);
                    if (add > 0) { wm.move.translate(add, add); SwingUtilities.invokeLater(boardPanel::revalidate); }
                    grid.set(wm.move.x, wm.move.y, WHITE); moves.add(new Point(wm.move));
                    betaPV = wm.pv; // 若开启 Beta，可看到白的 PV
                    if (checkWin(wm.move.x,wm.move.y,WHITE)) {
                        gameOver = true;
                        SwingUtilities.invokeLater(() -> {
                            status.setText("演示结束：白胜");
                            history.finishAndStore(copyBoard(), "白(AI)");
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

    // ===== 基本判断与工具 =====
    private boolean checkWin(int x, int y, int color) {
        int[][] d = {{1,0},{0,1},{1,1},{1,-1}};
        for (int[] v : d)
            if (1 + count(x,y,v[0],v[1],color) + count(x,y,-v[0],-v[1],color) >= 5) return true;
        return false;
    }
    private int count(int x,int y,int dx,int dy,int color){
        int c=0; for(int i=x+dx,j=y+dy; grid.in(i,j)&&grid.get(i,j)==color; i+=dx,j+=dy) c++; return c;
    }
    private boolean inBoard(int x,int y){ return grid.in(x,y); }

    private int[][] copyBoard() {
        int[][] snap = new int[grid.N][grid.N];
        for (int i = 0; i < grid.N; i++) System.arraycopy(grid.cells[i], 0, snap[i], 0, grid.N);
        return snap;
    }

    // 强制拍：一手成五
    private Point findWinningMove(int color) {
        for (int i=0;i<grid.N;i++) for (int j=0;j<grid.N;j++) if (grid.get(i,j)==EMPTY) {
            grid.set(i,j,color);
            boolean win = checkWin(i,j,color);
            grid.set(i,j,EMPTY);
            if (win) return new Point(i,j);
        }
        return null;
    }

    // ===== 棋盘面板（支持可扩张网格 + Beta 叠加） =====
    private class BoardPanel extends JPanel {
        BoardPanel() {
            setBackground(new Color(238,197,120));
            addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) {
                    if (gameOver || demoMode) return;
                    Point p = posToCell(e.getX(), e.getY());
                    if (p == null) return;

                    if (gameMode == GameMode.PVP) {
                        if (grid.get(p.x, p.y) != EMPTY) return;
                        // 若触边则扩张
                        int add = grid.ensureMarginAround(p.x, p.y, EDGE_MARGIN, GROW_ADD);
                        if (add > 0) { p.translate(add, add); boardPanel.revalidate(); }
                        int color = currentColor;
                        grid.set(p.x, p.y, color); moves.add(new Point(p));
                        betaPV = Collections.emptyList();
                        if (checkWin(p.x,p.y,color)) {
                            gameOver = true;
                            status.setText(color==BLACK ? "黑方胜利" : "白方胜利");
                            history.finishAndStore(copyBoard(), color==BLACK ? "黑方(玩家)" : "白方(玩家)");
                        } else {
                            currentColor = (color == BLACK) ? WHITE : BLACK;
                            status.setText(currentColor == BLACK ? "轮到：黑方" : "轮到：白方");
                        }
                        repaint(); return;
                    }

                    // PVE
                    if (!playerTurn) return;
                    if (grid.get(p.x, p.y) != EMPTY) return;

                    // 若触边则扩张
                    int add = grid.ensureMarginAround(p.x, p.y, EDGE_MARGIN, GROW_ADD);
                    if (add > 0) { p.translate(add, add); boardPanel.revalidate(); }

                    grid.set(p.x, p.y, BLACK); moves.add(new Point(p));
                    betaPV = Collections.emptyList(); // 玩家落子后清掉旧主线
                    if (checkWin(p.x,p.y,BLACK)) {
                        gameOver = true;
                        status.setText("玩家胜利");
                        history.finishAndStore(copyBoard(), "玩家(黑)");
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
            int pad = Math.max(16, Math.min(w, h) / 40);
            int cell = Math.max(10, Math.min((w - pad*2)/(grid.N-1), (h - pad*2)/(grid.N-1)));
            int startX = (w - cell*(grid.N-1)) / 2;
            int startY = (h - cell*(grid.N-1)) / 2;

            // 网格
            g2.setColor(Color.DARK_GRAY);
            for (int i = 0; i < grid.N; i++) {
                int y = startY + i * cell;
                int x = startX + i * cell;
                g2.drawLine(startX, y, startX + cell*(grid.N-1), y);
                g2.drawLine(x, startY, x, startY + cell*(grid.N-1));
            }
            // 星位
            int[] stars = starIndices(grid.N);
            for (int sx: stars) for (int sy: stars) {
                if (0<=sx && sx<grid.N && 0<=sy && sy<grid.N)
                    g2.fillOval(startX + sx*cell - 3, startY + sy*cell - 3, 6, 6);
            }

            // 棋子
            int stoneR = Math.max(6, (int)(cell * 0.45));
            for (int i = 0; i < grid.N; i++)
                for (int j = 0; j < grid.N; j++) {
                    int v = grid.get(i,j);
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

            // 最后一步高亮
            if (!moves.isEmpty()) {
                Point last = moves.get(moves.size()-1);
                int cx = startX + last.x * cell, cy = startY + last.y * cell;
                g2.setColor(Color.RED);
                g2.drawRect(cx - stoneR - 2, cy - stoneR - 2, stoneR*2 + 4, stoneR*2 + 4);
            }

            // Beta 主线叠加（虚线圈 + 连线）
            if (showBetaOverlay && betaPV != null && !betaPV.isEmpty()) {
                Stroke old = g2.getStroke();
                g2.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1f, new float[]{6,6}, 0));
                g2.setColor(new Color(0, 100, 255, 180));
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
            int cell = Math.max(10, Math.min((w - pad*2)/(grid.N-1), (h - pad*2)/(grid.N-1)));
            int startX = (w - cell*(grid.N-1)) / 2;
            int startY = (h - cell*(grid.N-1)) / 2;

            int xi = Math.round((mx - startX) / (float) cell);
            int yi = Math.round((my - startY) / (float) cell);
            if (xi < 0 || yi < 0 || xi >= grid.N || yi >= grid.N) return null;
            int cx = startX + xi*cell, cy = startY + yi*cell;
            if (Math.max(Math.abs(mx - cx), Math.abs(my - cy)) <= cell / 2) return new Point(xi, yi);
            return null;
        }

        private int[] starIndices(int N){
            if (N <= 11) { // 小盘面时取近似 1/3、2/3
                int a = Math.max(2, N/3);
                int b = N/2;
                int c = Math.min(N-3, N - 1 - a);
                return new int[]{a,b,c};
            }
            if (N == 15) return new int[]{3,7,11}; // 经典 15 路星位
            // 通用：四分点与中心
            int q1 = Math.max(2, Math.round(N/4f));
            int mid = N/2;
            int q3 = Math.min(N-3, Math.round(3*N/4f));
            return new int[]{q1, mid, q3};
        }
    }

    // ===== 历史记录 =====
    private static class HistoryEntry {
        final int[][] snapshot; final String winner; final long durationMillis;
        HistoryEntry(int[][] snap, String winner, long dur) {
            this.snapshot = snap; this.winner = winner; this.durationMillis = dur;
        }
    }
    private static class HistoryManager {
        private final List<HistoryEntry> entries = new ArrayList<>();
        private Instant start;
        void startStopwatch() { start = Instant.now(); }
        void finishAndStore(int[][] snap, String winner) {
            long dur = start == null ? 0L : Duration.between(start, Instant.now()).toMillis();
            entries.add(new HistoryEntry(snap, winner, dur));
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
                        "<html>胜者: %s<br/>用时: %.1fs</html>",
                        e.winner, e.durationMillis/1000.0));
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

    // ===== 可扩张网格 =====
    static final class FlexGrid {
        int N;
        int[][] cells;
        final List<Point> moves; // 引用外部 moves，扩张时需要平移历史

        FlexGrid(int n, List<Point> moves) {
            this.N = n;
            this.moves = moves;
            this.cells = new int[n][n];
        }
        boolean in(int x,int y){ return 0<=x && x<N && 0<=y && y<N; }
        int get(int x,int y){ return cells[x][y]; }
        void set(int x,int y,int v){ cells[x][y]=v; }

        /**
         * 确保 (x,y) 周围有足够边距；如需扩张则对称扩张（上下左右各加 add），并整体平移历史坐标。
         * @return 实际扩张 add（0 表示未扩张）
         */
        int ensureMarginAround(int x, int y, int margin, int add) {
            boolean needTop = (x < margin);
            boolean needLeft = (y < margin);
            boolean needBottom = (x >= N - margin);
            boolean needRight = (y >= N - margin);
            if (!(needTop || needLeft || needBottom || needRight)) return 0;

            int grow = Math.max(1, add);
            int newN = N + grow*2;
            int[][] neo = new int[newN][newN];

            // 拷贝到新棋盘（整体平移 +grow,+grow）
            for (int i=0;i<N;i++)
                System.arraycopy(cells[i], 0, neo[i+grow], grow, N);
            cells = neo;
            N = newN;

            // moves 坐标整体平移
            for (int k=0;k<moves.size();k++){
                Point p = moves.get(k);
                p.translate(grow, grow);
            }
            return grow;
        }
    }

    // ===== MCTS 引擎（PUCT + 前沿候选 + 重兵 rollouts） =====
    static class MctsEngine {
        public static final int EMPTY=0, BLACK=1, WHITE=2;
        private final int timeMs;
        private final int frontierR = 2;
        private final double cPuct = 1.5;

        public MctsEngine(int timeMs){ this.timeMs=timeMs; }

        // 返回“最佳落点 + 一条 PV（最大访问路径）”
        static class Best {
            final Point move; final List<Point> pv;
            Best(Point m, List<Point> pv){ this.move=m; this.pv=pv; }
        }

        public Best bestMoveWithPV(int[][] snap, int meColor, List<Point> lastMoves, int pvMaxLen){
            Board b = new Board(snap, meColor, lastMoves);
            Node root = new Node(null, null, meColor);
            root.candidates = genCandidates(b);

            long end = System.nanoTime() + (long)timeMs * 1_000_000L;
            while (System.nanoTime() < end){
                Board bb = b.cloneBoard();
                simulateOnce(root, bb, meColor);
            }

            // 选访问数最大的子
            String bestK = null; Node bestCh = null; int bestN=-1;
            for (String kk : root.candidates){
                Node ch = root.children.get(kk);
                int n = (ch==null ? 0 : ch.N);
                if (n>bestN){ bestN=n; bestK=kk; bestCh=ch; }
            }
            Point bestMove = bestK!=null ? parseKey(bestK) : fallbackCenter(b);

            // 沿“最大访问计数”构建一条浅主线（不走到终局，限制长度）
            List<Point> pv = new ArrayList<>();
            if (bestK != null) {
                pv.add(new Point(bestMove));
                Board tmp = b.cloneBoard();
                tmp.play(bestMove.x, bestMove.y);
                Node cur = bestCh;
                for (int i=1; i<pvMaxLen && cur!=null; i++){
                    String nextK = null; Node nextCh = null; int bestChildN=-1;
                    for (String ck : cur.candidates){
                        Node kid = cur.children.get(ck);
                        int n = (kid==null?0:kid.N);
                        if (n>bestChildN){ bestChildN=n; nextK=ck; nextCh=kid; }
                    }
                    if (nextK==null) break;
                    Point p = parseKey(nextK);
                    pv.add(new Point(p));
                    tmp.play(p.x, p.y);
                    cur = nextCh;
                }
            }

            return new Best(bestMove, pv);
        }

        private void simulateOnce(Node node, Board b, int rootPlayer){
            Node cur=node; String lastK=null;
            // Selection
            while (true){
                if (terminalCheck(b, lastK)) { backprop(cur, winnerOf(b, lastK, rootPlayer), rootPlayer); return; }
                if (cur.candidates==null || cur.candidates.isEmpty()){
                    cur.candidates = genCandidates(b);
                }
                progressiveUnlock(cur);
                Child sel = selectChild(cur);
                if (sel.child==null){
                    // Expand
                    Node child = new Node(cur, sel.kk, b.turn);
                    cur.children.put(sel.kk, child);
                    // 走一步
                    Point p = parseKey(sel.kk);
                    b.play(p.x, p.y);
                    // Rollout
                    double v = rollout(b, 80, rootPlayer);
                    backprop(child, v, rootPlayer);
                    return;
                }else{
                    Point p = parseKey(sel.kk);
                    b.play(p.x, p.y);
                    cur = sel.child; lastK=sel.kk;
                }
            }
        }

        static String key(int x,int y){ return x+","+y; }
        static Point parseKey(String k){ String[] a=k.split(","); return new Point(Integer.parseInt(a[0]), Integer.parseInt(a[1])); }

        static class Board {
            final int N;
            final int[][] g;
            int turn;
            final ArrayDeque<Point> last = new ArrayDeque<>();
            Board(int[][] snap, int me, List<Point> lastMoves){
                N = snap.length; g = new int[N][N];
                for(int i=0;i<N;i++) System.arraycopy(snap[i],0,g[i],0,N);
                turn = me;
                int m = Math.min(6, lastMoves.size());
                for(int i=lastMoves.size()-m;i<lastMoves.size();i++) last.addLast(new Point(lastMoves.get(i)));
            }
            Board cloneBoard(){
                int[][] h = new int[N][N];
                for(int i=0;i<N;i++) System.arraycopy(g[i], 0, h[i], 0, N);
                Board b = new Board(h, turn, new ArrayList<>());
                b.last.clear(); b.last.addAll(this.last);
                return b;
            }
            boolean in(int x,int y){ return 0<=x && x<N && 0<=y && y<N; }
            int get(int x,int y){ return g[x][y]; }
            void set(int x,int y,int v){ g[x][y]=v; }
            void play(int x,int y){ g[x][y]=turn; last.addLast(new Point(x,y)); if (last.size()>6) last.removeFirst(); turn=3-turn; }
            boolean five(Point p, int color){
                int[][] ds={{1,0},{0,1},{1,1},{1,-1}};
                for(int[] d:ds){
                    int c=1; int i=p.x+d[0], j=p.y+d[1];
                    while(in(i,j) && g[i][j]==color){ c++; i+=d[0]; j+=d[1]; }
                    i=p.x-d[0]; j=p.y-d[1];
                    while(in(i,j) && g[i][j]==color){ c++; i-=d[0]; j-=d[1]; }
                    if(c>=5) return true;
                }
                return false;
            }
        }

        static class Node {
            final Node parent;
            final String moveK;
            final int playerToMove;
            int N=0; double W=0;
            Map<String, Node> children = new HashMap<>();
            List<String> candidates = new ArrayList<>();
            Map<String, Double> prior = new HashMap<>();
            int unlocked = 0;
            Node(Node p, String mk, int ptm){ parent=p; moveK=mk; playerToMove=ptm; }
            double Q(){ return N==0 ? 0.0 : W/N; }
        }
        static class Child { String kk; Node child; Child(String k, Node c){ kk=k; child=c; } }

        private List<String> genCandidates(Board b){
            List<String> out = new ArrayList<>();
            // 强制：我方成5
            Set<String> force = new LinkedHashSet<>();
            addMustMoves(b, b.turn, force);
            if(!force.isEmpty()){ out.addAll(force); return out; }
            // 强制：挡对手成5
            addBlockMoves(b, 3-b.turn, force);
            if(!force.isEmpty()){ out.addAll(force); return out; }

            // 前沿
            boolean[][] mark = new boolean[b.N][b.N];
            boolean has=false;
            for (int i=0;i<b.N;i++) for (int j=0;j<b.N;j++) if (b.get(i,j)!=EMPTY){
                has=true;
                for(int dx=-frontierR; dx<=frontierR; dx++)
                    for(int dy=-frontierR; dy<=frontierR; dy++){
                        int x=i+dx,y=j+dy;
                        if (b.in(x,y) && b.get(x,y)==EMPTY && !mark[x][y]){
                            mark[x][y]=true; out.add(key(x,y));
                        }
                    }
            }
            if (!has) { int c=b.N/2; out.add(key(c,c)); return out; }

            // 按先验排序
            out.sort((a,bk)-> Double.compare(priorP(b,bk), priorP(b,a)));
            return out;
        }
        private void addMustMoves(Board b, int me, Set<String> out){
            for (int x=0;x<b.N;x++) for(int y=0;y<b.N;y++) if (b.get(x,y)==EMPTY){
                b.set(x,y,me); boolean win = b.five(new Point(x,y), me); b.set(x,y,EMPTY);
                if (win) out.add(key(x,y));
            }
        }
        private void addBlockMoves(Board b, int opp, Set<String> out){
            for (int x=0;x<b.N;x++) for(int y=0;y<b.N;y++) if (b.get(x,y)==EMPTY){
                b.set(x,y,opp); boolean win = b.five(new Point(x,y), opp); b.set(x,y,EMPTY);
                if (win) out.add(key(x,y));
            }
        }
        private double priorP(Board b, String kk){
            Point p = parseKey(kk);
            double base = 0.2;
            for(Point mv : b.last){
                int d = Math.max(Math.abs(mv.x-p.x), Math.abs(mv.y-p.y));
                if (d==1) base = Math.max(base, 0.6);
                else if (d==2) base = Math.max(base, 0.4);
            }
            return base;
        }

        private void progressiveUnlock(Node n){
            int K0=16; double a=6, alpha=0.5;
            int target = K0 + (int)Math.floor(a*Math.pow(Math.max(1, n.parent==null?0:n.parent.N), alpha));
            int till = Math.min(target, n.candidates.size());
            for(int i=n.unlocked;i<till;i++){
                String kk = n.candidates.get(i);
                n.prior.putIfAbsent(kk, 0.2);
            }
            n.unlocked = till;
        }
        private Child selectChild(Node n){
            double best=-1e9; String bestK=null; Node bestCh=null;
            double sqrtNp = Math.sqrt(Math.max(1, n.N));
            for(int i=0;i<n.unlocked;i++){
                String kk = n.candidates.get(i);
                Node ch = n.children.get(kk);
                double Q = ch==null ? 0.0 : ch.Q();
                double P = n.prior.getOrDefault(kk, 0.2);
                int Nc = ch==null ? 0 : ch.N;
                double U = Q + cPuct * P * sqrtNp / (1 + Nc);
                if (U>best){ best=U; bestK=kk; bestCh=ch; }
            }
            return new Child(bestK, bestCh);
        }

        private double rollout(Board b, int cap, int root){
            String lastK=null;
            for(int t=0;t<cap;t++){
                if (terminalCheck(b, lastK)) return winnerOf(b, lastK, root);
                String mv = heavyGreedy(b);
                if (mv==null) return 0.5;
                Point p = parseKey(mv);
                b.play(p.x, p.y);
                lastK = mv;
            }
            return 0.5; // 简易收尾
        }
        private String heavyGreedy(Board b){
            // 成5优先
            Set<String> force = new LinkedHashSet<>();
            addMustMoves(b, b.turn, force);
            if (!force.isEmpty()) return force.iterator().next();
            addBlockMoves(b, 3-b.turn, force);
            if (!force.isEmpty()) return force.iterator().next();

            List<String> cands = genCandidates(b);
            if (cands.isEmpty()) return null;
            int top = Math.min(12, cands.size());
            return cands.get(ThreadLocalRandom.current().nextInt(top));
        }

        private boolean terminalCheck(Board b, String lastK){
            if (lastK==null) return false;
            Point p = parseKey(lastK);
            int who = 3-b.turn; // 刚刚落子的一方
            return b.five(p, who);
        }
        private double winnerOf(Board b, String lastK, int rootPlayer){
            Point p = parseKey(lastK);
            int who = 3-b.turn;
            return (who==rootPlayer) ? 1.0 : 0.0;
        }
        private void backprop(Node n, double v, int root){
            Node cur=n;
            while (cur!=null){
                cur.N += 1;
                cur.W += v;
                v = 1.0 - v;
                cur = cur.parent;
            }
        }
        private Point fallbackCenter(Board b){
            int c=b.N/2; return new Point(c,c);
        }
    }

    // ===== 入口 =====
    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new GomokuGUIadvanced_v11MCTS().setVisible(true));
    }

    // ===== 小工具 =====
    private void updateBetaButtonText() {
        betaBtn.setText(showBetaOverlay ? "Beta on" : "Beta off");
    }
}
