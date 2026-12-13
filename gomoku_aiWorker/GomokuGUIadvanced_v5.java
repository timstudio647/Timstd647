package Isolatedfunc;

import javax.swing.*;
import javax.swing.border.LineBorder;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.event.*;
import java.io.File;
import java.io.PrintWriter;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.List;
import java.util.Scanner;

/**
 * v5: UI 优化（右侧控制区、PVE/PVP、按钮样式、历史对局滚动更灵敏） + 保留 v4 的 AI 内核与渲染冻结机制
 */
public class GomokuGUIadvanced_v5 extends JFrame {

    // --- Board/UI constants ---
    static final int SIZE = 15, CELL = 36, PADDING = 30, STONE = 16;
    static final int PANEL_W = PADDING * 2 + CELL * (SIZE - 1);
    static final int PANEL_H = PADDING * 2 + CELL * (SIZE - 1);
    static final int EMPTY = 0, BLACK = 1, WHITE = 2;

    // --- Difficulty & time rules ---
    // 0=Easy(defense, player ∞), 1=Normal(20s), 2=Hard(15s)
    private int difficulty = 1;
    private final int[] ATTACK_W   = {80, 100, 150};
    private final int[] DEFENSE_W  = {130, 100, 80};
    private final int[] DEPTH      = {2, 3, 3};
    private final int[] CAND_RANGE = {2, 2, 3};
    private final int[] PLAYER_TIME_SEC = {Integer.MAX_VALUE, 20, 15};
    private final int AI_TIME_SEC = 20;

    // --- UI widgets ---
    private BoardPanel boardPanel;
    private JLabel status, aiTimerLabel, playerTimerLabel;
    private JButton newBtn, undoBtn, saveBtn, loadBtn, switchBtn, demoBtn, historyBtn;
    private JComboBox<String> diffBox, modeBox;

    private enum GameMode { PVE, PVP }
    private GameMode gameMode = GameMode.PVE;

    // PVP 用
    private int currentColor = BLACK;
    // PVP 里“切换先手”用；PVE 保持玩家始终为黑，切换的是谁先走
    private boolean humanAsBlack = true;

    // --- Game state ---
    private final int[][] board = new int[SIZE][SIZE];
    private final java.util.List<Point> moves = new ArrayList<>();
    private boolean playerTurn = true;   // PVE：是否轮到玩家（黑）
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

    // --- 渲染冻结：AI 思考期间只画快照，避免“幽灵棋子” ---
    private volatile boolean freezePaint = false;
    private int[][] paintSnapshot = null;

    public GomokuGUIadvanced_v5() {
        super("Gomoku – 五子棋 v5");
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setLayout(new BorderLayout());

        // 棋盘
        boardPanel = new BoardPanel();
        boardPanel.setPreferredSize(new Dimension(PANEL_W, PANEL_H));
        add(boardPanel, BorderLayout.CENTER);

        // 顶部计时条（与 codex 版一致）
        playerTimerLabel = new JLabel("玩家计时: ∞");
        playerTimerLabel.setFont(new Font("Microsoft YaHei", Font.BOLD, 16));
        playerTimerLabel.setForeground(new Color(30, 30, 30));

        aiTimerLabel = new JLabel("AI: 待机");
        aiTimerLabel.setFont(new Font("Microsoft YaHei", Font.BOLD, 16));
        aiTimerLabel.setForeground(new Color(30, 30, 30));

        JPanel timerBar = new JPanel(new FlowLayout(FlowLayout.CENTER, 24, 12));
        timerBar.setOpaque(true);
        timerBar.setBackground(new Color(255, 244, 210));
        timerBar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, new Color(220, 190, 120)));
        timerBar.add(playerTimerLabel);
        timerBar.add(aiTimerLabel);
        add(timerBar, BorderLayout.NORTH);

        // 右侧控制区（codex 风格美化）
        JPanel right = new JPanel();
        right.setBackground(new Color(247, 206, 120));
        right.setBorder(BorderFactory.createEmptyBorder(20, 18, 20, 18));
        right.setLayout(new BoxLayout(right, BoxLayout.Y_AXIS));
        right.setPreferredSize(new Dimension(260, PANEL_H));

        status = new JLabel("落子：玩家(黑)");
        status.setFont(new Font("Microsoft YaHei", Font.BOLD, 18));
        status.setForeground(new Color(70, 45, 20));
        status.setAlignmentX(Component.CENTER_ALIGNMENT);
        right.add(status);
        right.add(Box.createVerticalStrut(16));

        JLabel modeTitle = new JLabel("对战模式");
        modeTitle.setFont(new Font("Microsoft YaHei", Font.BOLD, 14));
        modeTitle.setForeground(new Color(90, 60, 30));
        modeTitle.setAlignmentX(Component.LEFT_ALIGNMENT);
        right.add(modeTitle);
        right.add(Box.createVerticalStrut(6));

        modeBox = new JComboBox<>(new String[]{"人机对战 (PVE)", "玩家对战 (PVP)"});
        modeBox.setSelectedIndex(0);
        modeBox.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
        modeBox.setFont(new Font("Microsoft YaHei", Font.PLAIN, 14));
        modeBox.setBackground(new Color(255, 239, 200));
        modeBox.setForeground(new Color(70, 45, 20));
        modeBox.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(new Color(220, 180, 90), 1, true),
                BorderFactory.createEmptyBorder(4, 8, 4, 8)));
        modeBox.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        modeBox.setFocusable(false);
        modeBox.setAlignmentX(Component.LEFT_ALIGNMENT);
        right.add(modeBox);
        right.add(Box.createVerticalStrut(16));

        JLabel diffTitle = new JLabel("AI 难度");
        diffTitle.setFont(new Font("Microsoft YaHei", Font.BOLD, 14));
        diffTitle.setForeground(new Color(90, 60, 30));
        diffTitle.setAlignmentX(Component.LEFT_ALIGNMENT);
        right.add(diffTitle);
        right.add(Box.createVerticalStrut(6));

        diffBox = new JComboBox<>(new String[]{"简单(防守)", "中等(平衡)", "困难(进攻)"});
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
        right.add(diffBox);
        right.add(Box.createVerticalStrut(20));

        newBtn     = createControlButton("新对局");
        undoBtn    = createControlButton("悔棋");
        saveBtn    = createControlButton("存盘");
        loadBtn    = createControlButton("读盘");
        switchBtn  = createControlButton("切换先手");
        demoBtn    = createControlButton("演示模式");
        historyBtn = createControlButton("历史对局");

        right.add(newBtn);     right.add(Box.createVerticalStrut(10));
        right.add(undoBtn);    right.add(Box.createVerticalStrut(10));
        right.add(saveBtn);    right.add(Box.createVerticalStrut(10));
        right.add(loadBtn);    right.add(Box.createVerticalStrut(10));
        right.add(switchBtn);  right.add(Box.createVerticalStrut(10));
        right.add(demoBtn);    right.add(Box.createVerticalStrut(10));
        right.add(historyBtn); right.add(Box.createVerticalGlue());

        add(right, BorderLayout.EAST);

        // 事件
        newBtn.addActionListener(e -> { stopDemoIfRunning(); reset(); });
        undoBtn.addActionListener(e -> { if (!demoMode) undoOnePair(); });
        saveBtn.addActionListener(e -> saveGame());
        loadBtn.addActionListener(e -> { stopDemoIfRunning(); loadGame(); });
        switchBtn.addActionListener(e -> { stopDemoIfRunning(); toggleFirst(); });
        modeBox.addActionListener(e -> {
            GameMode selected = modeBox.getSelectedIndex() == 0 ? GameMode.PVE : GameMode.PVP;
            if (selected != gameMode) {
                stopDemoIfRunning();
                gameMode = selected;
                applyModeSettings();
                reset();
            }
        });
        diffBox.addActionListener(e -> {
            difficulty = diffBox.getSelectedIndex();
            updatePlayerTimerLabelForDifficulty();
        });
        demoBtn.addActionListener(e -> toggleDemoMode());
        historyBtn.addActionListener(e -> new HistoryViewer(this, history).setVisible(true));

        // 玩家倒计时（100ms tick）
        playerTimer = new javax.swing.Timer(100, e -> onPlayerTick());

        applyModeSettings();
        pack();
        setLocationRelativeTo(null);
        reset();
    }

    private JButton createControlButton(String text) {
        JButton btn = new JButton(text);
        btn.setFont(new Font("Microsoft YaHei", Font.BOLD, 14));
        btn.setForeground(new Color(80, 45, 20));
        btn.setBackground(new Color(255, 230, 180));
        btn.setFocusPainted(false);
        btn.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(new Color(220, 180, 90), 1, true),
                BorderFactory.createEmptyBorder(8, 14, 8, 14)));
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        btn.setAlignmentX(Component.CENTER_ALIGNMENT);
        btn.setOpaque(true);
        btn.addMouseListener(new MouseAdapter() {
            @Override public void mouseEntered(MouseEvent e) { btn.setBackground(new Color(255, 240, 200)); }
            @Override public void mouseExited (MouseEvent e) { btn.setBackground(new Color(255, 230, 180)); }
            @Override public void mousePressed(MouseEvent e)  { btn.setBackground(new Color(255, 220, 160)); }
            @Override public void mouseReleased(MouseEvent e) {
                btn.setBackground(btn.contains(e.getPoint()) ? new Color(255, 240, 200) : new Color(255, 230, 180));
            }
        });
        return btn;
    }

    // ====================== Game control ======================

    private void applyModeSettings() {
        boolean isPve = gameMode == GameMode.PVE;
        diffBox.setEnabled(isPve);
        demoBtn.setEnabled(isPve);
        aiTimerLabel.setText(isPve ? "AI: 待机" : "AI: 已禁用");
        aiTimerLabel.setForeground(isPve ? new Color(30,30,30) : new Color(130,130,130));
        if (!isPve) {
            if (demoMode) stopDemoIfRunning();
            demoMode = false;
            demoBtn.setText("演示模式");
        }
    }

    private void reset() {
        for (int i = 0; i < SIZE; i++) Arrays.fill(board[i], EMPTY);
        moves.clear();
        gameOver = false;
        freezePaint = false;
        paintSnapshot = null;

        history.startStopwatch();

        if (gameMode == GameMode.PVE) {
            // PVE：玩家始终为黑，切换先手 = 是否从玩家开始
            playerTurn = humanAsBlack;
            status.setText(playerTurn ? "落子：玩家(黑)" : "AI 先手中...");
            updatePlayerTimerLabelForDifficulty();
            if (playerTurn && !demoMode) startPlayerTimer();
            else if (!playerTurn && !demoMode) aiMove();
            else if (demoMode) startAIDemoLoop();
        } else {
            // PVP
            playerTimer.stop();
            currentColor = humanAsBlack ? BLACK : WHITE; // 谁先手
            status.setText(currentColor == BLACK ? "轮到：黑方" : "轮到：白方");
            playerTimerLabel.setText(currentColor == BLACK ? "黑方准备落子" : "白方准备落子");
            playerTimerLabel.setForeground(new Color(60,60,60));
        }
        boardPanel.repaint();
    }

    private void toggleFirst() {
        if (gameMode == GameMode.PVE) {
            humanAsBlack = !humanAsBlack; // 仅决定是否玩家先手（玩家仍执黑，AI 执白）
            JOptionPane.showMessageDialog(this, humanAsBlack ? "玩家先手" : "电脑先手");
        } else {
            humanAsBlack = !humanAsBlack; // PVP：切换黑白先手
            JOptionPane.showMessageDialog(this, humanAsBlack ? "黑方先手" : "白方先手");
        }
        reset();
    }

    private void undoOnePair() {
        if (moves.isEmpty()) return;

        if (gameMode == GameMode.PVP) {
            Point last = moves.remove(moves.size() - 1);
            board[last.x][last.y] = EMPTY;
            gameOver = false;
            int starting = humanAsBlack ? BLACK : WHITE;
            currentColor = (moves.size() % 2 == 0) ? starting : (starting == BLACK ? WHITE : BLACK);
            status.setText(currentColor == BLACK ? "轮到：黑方" : "轮到：白方");
            boardPanel.repaint();
            return;
        }

        // PVE：悔最近一对（玩家+AI）
        int count = Math.min(2, moves.size());
        while (count-- > 0) {
            Point p = moves.remove(moves.size() - 1);
            board[p.x][p.y] = EMPTY;
        }
        gameOver = false;
        playerTurn = true;
        status.setText("落子：玩家(黑)");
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

            if (gameMode == GameMode.PVE) {
                playerTurn = true;
                status.setText("落子：玩家(黑)");
                startPlayerTimer();
            } else {
                int starting = humanAsBlack ? BLACK : WHITE;
                currentColor = (moves.size() % 2 == 0) ? starting : (starting == BLACK ? WHITE : BLACK);
                status.setText(currentColor == BLACK ? "轮到：黑方" : "轮到：白方");
                playerTimerLabel.setText(currentColor == BLACK ? "黑方准备落子" : "白方准备落子");
            }
            boardPanel.repaint();
        } catch (Exception e) {
            JOptionPane.showMessageDialog(this, "读取失败: " + e.getMessage());
        }
    }

    // ====================== Timers ======================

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
        if (gameMode != GameMode.PVE) { playerTimer.stop(); return; }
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
            status.setText("玩家超时，判负");
            history.finishAndStore(copyBoard(), "AI(白)", difficulty);
            boardPanel.repaint();
            return;
        }
        double s = remain / 1000.0;
        playerTimerLabel.setText(String.format("玩家计时: %.1fs", s));
        playerTimerLabel.setForeground(s <= 5.0 ? Color.RED : new Color(30, 30, 30));
    }

    // ================== Human→Black; AI→White ==================

    private void aiMove() {
        if (gameMode != GameMode.PVE) return;

        new Thread(() -> {
            // 冻结渲染：用快照绘制，避免显示AI试算的临时落子
            freezePaint = true;
            paintSnapshot = copyBoard();

            aiDeadlineNanos = System.nanoTime() + AI_TIME_SEC * 1_000_000_000L;
            SwingUtilities.invokeLater(() -> aiTimerLabel.setText("AI: 思考中..."));

            long start = System.currentTimeMillis();
            Point move = computeAIMoveSmart(); // 保持 v4 AI 入口
            if (move == null) move = new Point(SIZE / 2, SIZE / 2); // 兜底

            board[move.x][move.y] = WHITE;
            moves.add(move);
            boolean win = checkWin(move.x, move.y, WHITE);
            long used = System.currentTimeMillis() - start;

            // 解除冻结
            freezePaint = false;
            paintSnapshot = null;

            final boolean fwin = win;
            final long fused = used;
            SwingUtilities.invokeLater(() -> {
                aiTimerLabel.setText(String.format("AI: %.2f 秒", fused / 1000.0));
                if (fwin) {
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

    // ================== Demo mode (AI vs AI) ==================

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
            boolean blackTurn = playerTurn; // 保持谁先手
            history.startStopwatch();

            while (demoMode && !gameOver) {
                // 黑方（AI 代走）
                if (blackTurn) {
                    freezePaint = true; paintSnapshot = copyBoard();
                    aiDeadlineNanos = System.nanoTime() + AI_TIME_SEC * 1_000_000_000L;
                    Point bm = computeAIMoveSmartForColor(BLACK);
                    if (bm == null) bm = new Point(SIZE / 2, SIZE / 2);
                    board[bm.x][bm.y] = BLACK;
                    moves.add(bm);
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
                    SwingUtilities.invokeLater(boardPanel::repaint);
                }

                sleepQuiet(400);
                if (!demoMode || gameOver) break;

                // 白方（AI）
                freezePaint = true; paintSnapshot = copyBoard();
                aiDeadlineNanos = System.nanoTime() + AI_TIME_SEC * 1_000_000_000L;
                Point wm = computeAIMoveSmart();
                if (wm == null) wm = new Point(SIZE / 2, SIZE / 2);
                board[wm.x][wm.y] = WHITE;
                moves.add(wm);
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
                SwingUtilities.invokeLater(boardPanel::repaint);
                sleepQuiet(400);

                blackTurn = !blackTurn;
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

    // ====================== Helpers & win check ======================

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

    // ====================== Board panel ======================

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
                        if (checkWin(p.x, p.y, color)) {
                            gameOver = true;
                            status.setText(color == BLACK ? "黑方胜利" : "白方胜利");
                            history.finishAndStore(copyBoard(), color == BLACK ? "黑方(玩家)" : "白方(玩家)", difficulty);
                        } else {
                            currentColor = (color == BLACK) ? WHITE : BLACK;
                            status.setText(currentColor == BLACK ? "轮到：黑方" : "轮到：白方");
                        }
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

            // 网格
            g2.setColor(Color.DARK_GRAY);
            for (int i = 0; i < SIZE; i++) {
                int x = PADDING + i * CELL;
                g2.drawLine(PADDING, x, PADDING + CELL * (SIZE - 1), x);
                g2.drawLine(x, PADDING, x, PADDING + CELL * (SIZE - 1));
            }

            // 星位
            int[] stars = {3,7,11};
            for (int sx: stars) for (int sy: stars) {
                g2.fillOval(PADDING + sx*CELL - 3, PADDING + sy*CELL - 3, 6, 6);
            }

            // 用快照或实时棋盘绘制（v4 渲染冻结机制）
            int[][] drawBoard = (freezePaint && paintSnapshot != null) ? paintSnapshot : board;

            for (int i = 0; i < SIZE; i++)
                for (int j = 0; j < SIZE; j++) {
                    if (drawBoard[i][j] == EMPTY) continue;
                    int cx = PADDING + i * CELL, cy = PADDING + j * CELL;
                    if (drawBoard[i][j] == BLACK) {
                        g2.setColor(Color.BLACK);
                        g2.fillOval(cx - STONE, cy - STONE, STONE*2, STONE*2);
                    } else {
                        g2.setColor(Color.WHITE);
                        g2.fillOval(cx - STONE, cy - STONE, STONE*2, STONE*2);
                        g2.setColor(Color.BLACK);
                        g2.drawOval(cx - STONE, cy - STONE, STONE*2, STONE*2);
                    }
                }

            // 高亮最后一步
            if (!moves.isEmpty()) {
                Point last = moves.get(moves.size() - 1);
                int cx = PADDING + last.x * CELL, cy = PADDING + last.y * CELL;
                g2.setColor(Color.RED);
                g2.drawRect(cx - STONE - 2, cy - STONE - 2, STONE*2 + 4, STONE*2 + 4);
            }
        }

        private Point posToCell(int mx, int my) {
            int xi = Math.round((mx - PADDING) / (float) CELL);
            int yi = Math.round((my - PADDING) / (float) CELL);
            if (xi < 0 || yi < 0 || xi >= SIZE || yi >= SIZE) return null;
            int cx = PADDING + xi*CELL, cy = PADDING + yi*CELL;
            if (Math.max(Math.abs(mx - cx), Math.abs(my - cy)) <= CELL / 2) return new Point(xi, yi);
            return null;
        }
    }

    // ====================== History system ======================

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
        long countPlayerWins() {
            return entries.stream().filter(e -> e.winner.contains("玩家") || e.winner.contains("黑(AI)")).count();
        }
        long countAIWins() {
            return entries.stream().filter(e -> e.winner.contains("电脑") || e.winner.contains("白(AI)")).count();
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
                JScrollPane sp = new JScrollPane(listPanel);
                sp.getVerticalScrollBar().setUnitIncrement(48); // 提高滚动条灵敏度
                add(sp, BorderLayout.CENTER);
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

    // ====================== AI 核心（保持 v4 逻辑不变） ======================

    private Point computeAIMoveSmart() {
        // 1) 自己直接赢
        Point win = findWinningMove(WHITE);
        if (win != null) return win;
        // 2) 挡对手直接赢
        Point block = findWinningMove(BLACK);
        if (block != null) return block;
        // 3) 双活三
        Point dbl3 = findDoubleThreeCell(WHITE);
        if (dbl3 != null) return dbl3;
        // 4) 造势（冲四/活三）
        Point pattern = findAggressivePatternMove(WHITE);
        if (pattern != null) return pattern;

        // 5) 正常搜索（受时间预算限制）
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

    // 用于演示模式中由 AI 执行“黑方”回合（逻辑同白方，只换颜色）
    private Point computeAIMoveSmartForColor(int color) {
        int foe = (color == BLACK ? WHITE : BLACK);
        Point win = findWinningMove(color);
        if (win != null) return win;

        Point block = findWinningMove(foe);
        if (block != null) return block;

        Point dbl3 = findDoubleThreeCell(color);
        if (dbl3 != null) return dbl3;

        Point pattern = findAggressivePatternMove(color);
        if (pattern != null) return pattern;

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

    private int evaluateDynamic() {
        int totalStones = moves.size();
        double phase = totalStones < 20 ? 0.5 : totalStones < 60 ? 1.0 : 1.5;
        int atk = evaluateFor(WHITE, true);
        int def = evaluateFor(BLACK, false);
        return (int)(atk * ATTACK_W[difficulty] * phase - def * DEFENSE_W[difficulty]);
    }

    private int alphabetaIterative(int depth, int alpha, int beta, boolean max) {
        if (System.nanoTime() >= aiDeadlineNanos || depth == 0) return evaluateDynamic();
        List<Point> cand = genCandidates();
        if (cand.isEmpty()) return evaluateDynamic();

        if (max) {
            int val = Integer.MIN_VALUE/4;
            for (Point p : cand) {
                if (System.nanoTime() >= aiDeadlineNanos) break;
                board[p.x][p.y] = WHITE;
                int sc = checkWin(p.x,p.y,WHITE) ? Integer.MAX_VALUE/16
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
                board[p.x][p.y] = BLACK;
                int sc = checkWin(p.x,p.y,BLACK) ? Integer.MIN_VALUE/16
                        : alphabetaIterative(depth-1, alpha, beta, true);
                board[p.x][p.y] = EMPTY;
                if (sc < val) val = sc;
                if (val < beta) beta = val;
                if (alpha >= beta) break;
            }
            return val;
        }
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
        java.util.List<Point> bestMoves = new ArrayList<>();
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

    private boolean openEnd(int x,int y,int dx,int dy){
        int i=x+dx,j=y+dy;
        while(inBoard(i,j) && board[i][j]!=EMPTY){ i+=dx; j+=dy; }
        return inBoard(i,j);
    }

    private List<Point> genCandidates() {
        java.util.List<Point> out = new ArrayList<>();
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
        // 简单排序：倾向靠中心
        out.sort(Comparator.comparingInt(p -> (Math.abs(p.x-SIZE/2)+Math.abs(p.y-SIZE/2))));
        return out;
    }

    // ====================== main ======================

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new GomokuGUIadvanced_v5().setVisible(true));
    }
}

//current bugs: demo mode didn't works well(consecutive movement done by one side)


