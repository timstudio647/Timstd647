package Isolatedfunc;

import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.io.File;
import java.io.PrintWriter;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.Scanner;

public class GomokuGUIadvanced_v3 extends JFrame {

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
    private JComboBox<String> diffBox;

    // --- Game state ---
    private final int[][] board = new int[SIZE][SIZE];
    private final List<Point> moves = new ArrayList<>();
    private boolean playerTurn = true;
    private boolean gameOver = false;

    // --- Player timer (Swing) ---
    private javax.swing.Timer playerTimer;
    private long playerDeadlineMillis;

    // --- AI time budget (nanotime) ---
    private volatile long aiDeadlineNanos;

    // --- Demo mode (AI vs AI) ---
    private volatile boolean demoMode = false;
    private Thread demoThread;

    // --- History ---
    private final HistoryManager history = new HistoryManager();

    // --- Threat memory ---
    private final double[][] threatHeatHumanVsAI = new double[SIZE][SIZE];
    private final double[][] threatHeatAI_Black  = new double[SIZE][SIZE];
    private final double[][] threatHeatAI_White  = new double[SIZE][SIZE];
    private static final double THREAT_DECAY = 0.90;
    private static final double THREAT_BOOST = 1.00;
    private static final int    THREAT_PENALTY_UNIT = 100;

    // --- Search-view parameters (for evaluation/alpha-beta) ---
    private int searchMaxColor = WHITE;
    private double[][] evalThreatHeat = null;

    public GomokuGUIadvanced_v3() {
        super("Gomoku 五子棋 (v3)");

        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setLayout(new BorderLayout());

        boardPanel = new BoardPanel();
        boardPanel.setPreferredSize(new Dimension(PANEL_W, PANEL_H));
        add(boardPanel, BorderLayout.CENTER);

        // Top bar
        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT));
        status = new JLabel("落子：玩家(黑)");
        aiTimerLabel = new JLabel("AI: 待机");
        playerTimerLabel = new JLabel("玩家计时: ∞");

        newBtn = new JButton("新对局");
        undoBtn = new JButton("悔棋");
        saveBtn = new JButton("存盘");
        loadBtn = new JButton("读盘");
        switchBtn = new JButton("切换先手");
        demoBtn = new JButton("演示模式");
        historyBtn = new JButton("历史对局");
        diffBox = new JComboBox<>(new String[]{"简单(防守)", "中等(平衡)", "困难(进攻)"});
        diffBox.setSelectedIndex(difficulty);

        top.add(status);
        top.add(Box.createHorizontalStrut(8));
        top.add(newBtn);
        top.add(undoBtn);
        top.add(saveBtn);
        top.add(loadBtn);
        top.add(switchBtn);
        top.add(Box.createHorizontalStrut(8));
        top.add(new JLabel("难度:"));
        top.add(diffBox);
        top.add(Box.createHorizontalStrut(8));
        top.add(demoBtn);
        top.add(historyBtn);
        top.add(Box.createHorizontalStrut(8));
        top.add(playerTimerLabel);
        top.add(Box.createHorizontalStrut(8));
        top.add(aiTimerLabel);
        add(top, BorderLayout.NORTH);

        // actions
        newBtn.addActionListener(e -> { stopDemoIfRunning(); reset(); });
        undoBtn.addActionListener(e -> { if (!demoMode) undoOnePair(); });
        saveBtn.addActionListener(e -> saveGame());
        loadBtn.addActionListener(e -> { stopDemoIfRunning(); loadGame(); });
        switchBtn.addActionListener(e -> { stopDemoIfRunning(); toggleFirst(); });
        diffBox.addActionListener(e -> { difficulty = diffBox.getSelectedIndex(); updatePlayerTimerLabelForDifficulty(); });
        demoBtn.addActionListener(e -> toggleDemoMode());
        historyBtn.addActionListener(e -> new HistoryViewer(this, history).setVisible(true));

        // player swing timer every 100ms
        playerTimer = new javax.swing.Timer(100, e -> onPlayerTick());

        pack();
        setLocationRelativeTo(null);
        reset();
    }

    // ======= Game control =======

    private void reset() {
        for (int i = 0; i < SIZE; i++) Arrays.fill(board[i], EMPTY);
        moves.clear();
        gameOver = false;

        clearHeat(threatHeatHumanVsAI);
        clearHeat(threatHeatAI_Black);
        clearHeat(threatHeatAI_White);

        status.setText(playerTurn ? "落子：玩家(黑)" : "AI 先手中...");
        boardPanel.repaint();
        history.startStopwatch();

        if (demoMode) {
            startAIDemoLoop();
            return;
        }

        if (playerTurn) startPlayerTimer();
        else aiMove(); // AI 先手（白）
    }

    private void toggleFirst() {
        playerTurn = !playerTurn;
        JOptionPane.showMessageDialog(this, playerTurn ? "玩家先手" : "电脑先手");
        reset();
    }

    private void undoOnePair() {
        if (moves.isEmpty()) return;
        int cnt = Math.min(2, moves.size());
        while (cnt-- > 0) {
            Point p = moves.remove(moves.size() - 1);
            board[p.x][p.y] = EMPTY;
        }
        gameOver = false;
        playerTurn = true;
        status.setText("落子：玩家(黑)");
        clearHeat(threatHeatHumanVsAI); // 简单做法：悔棋后清空记忆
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
            playerTurn = true;
            boolean isBlack = true;
            while (sc.hasNextInt()) {
                int x = sc.nextInt(), y = sc.nextInt();
                board[x][y] = isBlack ? BLACK : WHITE;
                moves.add(new Point(x, y));
                isBlack = !isBlack;
            }
            status.setText("落子：玩家(黑)");
            boardPanel.repaint();
            startPlayerTimer();
        } catch (Exception e) {
            JOptionPane.showMessageDialog(this, "读取失败: " + e.getMessage());
        }
    }

    // ======= Timers =======

    private void updatePlayerTimerLabelForDifficulty() {
        if (PLAYER_TIME_SEC[difficulty] >= 1_000_000) {
            playerTimerLabel.setText("玩家计时: ∞");
            playerTimerLabel.setForeground(new Color(30, 30, 30));
        } else {
            playerTimerLabel.setText("玩家计时: " + PLAYER_TIME_SEC[difficulty] + "s");
            playerTimerLabel.setForeground(new Color(30, 30, 30));
        }
    }

    private void startPlayerTimer() {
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
        if (!playerTurn || gameOver || demoMode) {
            playerTimer.stop();
            return;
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

    // ======= Human click & AI move =======

    private void aiMove() {
        new Thread(() -> {
            aiDeadlineNanos = System.nanoTime() + AI_TIME_SEC * 1_000_000_000L;
            aiTimerLabel.setText("AI: 思考中...");

            // 更新 AI 对玩家威胁的“记忆”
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

    // ======= Demo mode (AI vs AI) =======

    private void toggleDemoMode() {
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
            boolean blackTurn = true; // 谁先手按当前 playerTurn 显示，但演示固定以 blackTurn 开始更直观
            history.startStopwatch();
            while (demoMode && !gameOver) {
                if (blackTurn) {
                    aiDeadlineNanos = System.nanoTime() + AI_TIME_SEC * 1_000_000_000L;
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
                } else {
                    aiDeadlineNanos = System.nanoTime() + AI_TIME_SEC * 1_000_000_000L;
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

    private void stopPlayerTimerSafe() {
        if (playerTimer.isRunning()) playerTimer.stop();
    }

    private static void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) {}
    }

    // ======= Threat Memory 基础方法 =======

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

    // ======= Helpers & win check =======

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

    // ======= Board panel =======

    private class BoardPanel extends JPanel {
        BoardPanel() {
            setBackground(new Color(238,197,120));
            addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) {
                    if (gameOver || demoMode) return;
                    if (!playerTurn) return;
                    Point p = posToCell(e.getX(), e.getY());
                    if (p == null || board[p.x][p.y] != EMPTY) return;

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
            g2.setColor(Color.DARK_GRAY);
            for (int i = 0; i < SIZE; i++) {
                int x = PADDING + i * CELL;
                g2.drawLine(PADDING, x, PADDING + CELL * (SIZE - 1), x);
                g2.drawLine(x, PADDING, x, PADDING + CELL * (SIZE - 1));
            }
            int[] stars = {3,7,11};
            for (int sx: stars) for (int sy: stars)
                g2.fillOval(PADDING + sx*CELL - 3, PADDING + sy*CELL - 3, 6, 6);

            for (int i = 0; i < SIZE; i++)
                for (int j = 0; j < SIZE; j++)
                    if (board[i][j] != EMPTY) {
                        int cx = PADDING + i * CELL, cy = PADDING + j * CELL;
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

    // ======= AI：搜索与评估（含 Threat Memory） =======

    private static int opponentOf(int color){ return color==BLACK? WHITE: BLACK; }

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

        // 5) 正常搜索（受时间限制）
        int bestScore = Integer.MIN_VALUE;
        Point best = null;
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

    // 用于演示模式：任意颜色
    private Point computeAIMoveSmartForColor(int color) {
        int foe = opponentOf(color);

        // 直接赢/挡
        Point win = findWinningMove(color);
        if (win != null) return win;
        Point block = findWinningMove(foe);
        if (block != null) return block;

        // 双活三
        Point dbl3 = findDoubleThreeCell(color);
        if (dbl3 != null) return dbl3;

        // 造势
        Point pattern = findAggressivePatternMove(color);
        if (pattern != null) return pattern;

        // 搜索
        int bestScore = Integer.MIN_VALUE;
        Point best = null;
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

        if (evalThreatHeat != null) {
            base = applyThreatPenalty(base, evalThreatHeat);
        }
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

    // ======= History system =======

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
     // 修正版统计方法
        long countPlayerWins() {
            // 只要胜者字符串中包含“玩家”就计入玩家胜
            return entries.stream()
                    .filter(e -> e.winner.contains("玩家"))
                    .count();
        }

        long countAIWins() {
            // 只要胜者字符串中包含“AI”或“电脑”就计入AI胜
            return entries.stream()
                    .filter(e -> e.winner.contains("AI") || e.winner.contains("电脑"))
                    .count();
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
            JScrollPane sp = new JScrollPane(listPanel);
            add(sp, BorderLayout.CENTER);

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

    

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new GomokuGUIadvanced_v3().setVisible(true));
    }
}
