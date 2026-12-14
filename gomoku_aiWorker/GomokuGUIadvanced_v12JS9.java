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
 * 五子棋 v12JS9 — 自由规则，五连或长连获胜。坐标沿用 board[x][y]。
 * Swing 只维护正式棋盘；搜索在独立局面上执行，按版本号交回结果。
 * 困难模式额外评估多线布局和先手，混合困难单独预留时间验证双方的连续威胁。简单和中等沿用 JS4。
 * JS9：并行进攻证明、静态搜索置换表、选择性延伸、按层预测预算与根节点反击复核。
 * JS8：混合困难增加唯一挡点延伸、旧攻点升级识别、受攻时转攻验证和分层预算。
 * JS7：混合困难增加强制交换后的延伸比较、二次布局证明与并行候选复核，移除固定复盘答案。
 * JS6：黑方先行，玩家与棋色分离。混合困难支持分阶段布局验证与跨回合着法排序。
 * JS5e：困难搜索按层回滚、紧凑查表、并行预思考。原版时限、层数与着法评分不变。
 * JS5：困难模式的安静着法试探、冲四后续与反击评估、增量威胁表、长考及随时落子。
 * 混合模式：连续冲四 + PVS；仅JS：窗口评分 + PVS；v3：传统 alpha-beta。
 */
public class GomokuGUIadvanced_v12JS9 extends JFrame {

    private static final boolean PARALLEL=!Boolean.getBoolean("gomoku.serial");
    private static void launch(Runnable job,String name) {
        Thread thread=new Thread(job,name);
        thread.setDaemon(true);
        thread.start();
    }

    // ====== 常量 ======
    static final int SIZE = 15;      // 15x15
    static final int EMPTY = 0, BLACK = 1, WHITE = 2;

    // 右栏统一宽度
    static final int SIDE_W = 200;
    static final Dimension SIDE_BTN = new Dimension(SIDE_W, 42);

    private int difficulty = 1; // 0 简单、1 中等、2 困难
    private final int[] PLAYER_TIME_SEC = {Integer.MAX_VALUE, 20, 15};
    private static final int AI_TIME_SEC = 20, LONG_AI_SEC = 72;
    private boolean timed = true;
    private JButton clockBtn, playNowBtn;
    private AtomicBoolean moveRequest;
    private javax.swing.Timer thinkingDisplay;
    private boolean activeHard;
    private long thoughtStart;

    // 模式
    private enum GameMode { PVE, PVP }
    private GameMode gameMode = GameMode.PVE;
    private boolean humanAsBlack = true;         // 新局黑先，旧存档首色由 firstColor 保留
    private int currentColor = BLACK;            // 当前轮到谁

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


    private boolean demoMode, demoPaused, showBetaOverlay, aiThinking;
    private List<Point> betaPV = Collections.emptyList();
    private final HistoryManager history = new HistoryManager();
    private int turnStamp;
    private int firstColor = BLACK;
    private SwingWorker<Point,List<Point>> worker;
    private javax.swing.Timer demoDelay;
    static final int[][] DIRS = {{0,1},{1,0},{1,1},{1,-1}};
    enum EngineMode { MIXED_V12, ONLY_JS, V3_COMPAT }
    private EngineMode engineMode = EngineMode.MIXED_V12;
    private JComboBox<String> engineBox;

    public GomokuGUIadvanced_v12JS9() {
        super("Gomoku — 五子棋 v12JS9");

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
        switchBtn.setToolTipText("切换双方棋色并开新局，黑方先行");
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
        clockBtn = createControlButton("关闭计时");
        clockBtn.setToolTipText("关闭后玩家不限时，困难 AI 可长考。切换时会重新计算当前的困难 AI 回合。");
        clockBtn.addActionListener(e -> toggleClock());
        right.add(clockBtn);
        right.add(Box.createVerticalStrut(8));
        playNowBtn = createControlButton("让 AI 立即落子");
        playNowBtn.setEnabled(false);
        playNowBtn.setToolTipText("结束本次搜索，使用当前可用的最佳着法");
        playNowBtn.addActionListener(e -> {
            if (moveRequest!=null && aiThinking) {
                moveRequest.set(true);
                playNowBtn.setEnabled(false);
            }
        });
        right.add(playNowBtn);
        right.add(Box.createVerticalStrut(6));
        ponderBox.setOpaque(false);
        ponderBox.setAlignmentX(Component.LEFT_ALIGNMENT);
        ponderBox.setForeground(new Color(70,45,20));
        ponderBox.setFont(new Font("Microsoft YaHei", Font.BOLD, 14));
        ponderBox.setToolTipText("混合困难下，长考和玩家回合可预演最多 4 种应手。关闭可降低 CPU 占用。");
        ponderBox.addActionListener(e->refreshPredictions());
        right.add(ponderBox);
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
            refreshPredictions();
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
        undoBtn.addActionListener(e -> { if (!demoMode && !demoPaused) undoOne(); });
        saveBtn.addActionListener(e -> saveGame());
        loadBtn.addActionListener(e -> loadGame());
        switchBtn.addActionListener(e -> { stopDemoIfRunning(); abortAIAndCleanup(); toggleFirst(); });
        diffBox.addActionListener(e -> {
            difficulty = diffBox.getSelectedIndex();
            refreshPredictions();
            if (playerTurn && !gameOver && !demoMode && !demoPaused) startPlayerTimer();
            else updatePlayerTimerLabelForDifficulty();
        });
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

        thinkingDisplay = new javax.swing.Timer(200, e -> showThinkingTime());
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
        clockBtn.setEnabled(isPve);
        ponderBox.setEnabled(isPve && PARALLEL && Runtime.getRuntime().availableProcessors()>=3);
        clockBtn.setText(isPve ? (timed ? "关闭计时" : "开启计时") : "PVP 无计时");
        modeBtn.setText(isPve ? "切换模式：PVE" : "切换模式：PVP");
        updateBetaButtonText();
        updatePlayerTimerLabelForDifficulty();
    }

    // 所有正式落子、回合切换、撤销都在事件线程执行。
    private void startNewGameImmediate() {
        reset();
    }

    private void toggleModeImmediate() {
        if (!moves.isEmpty() && !gameOver)
            history.finishAndStore(copyBoard(), "未完局-切换模式", difficulty);
        stopDemoIfRunning();
        gameMode = gameMode == GameMode.PVE ? GameMode.PVP : GameMode.PVE;
        showBetaOverlay = false;
        applyModeSettings();
        reset();
    }

    private void abortAIAndCleanup() {
        clearPredictions();
        if (activePrediction!=null) activePrediction.cancel();
        ++turnStamp;
        if (worker != null) worker.cancel(true);
        worker = null;
        if (demoDelay != null) demoDelay.stop();
        demoDelay = null;
        finishThinking();
        betaPV = Collections.emptyList();
        boardPanel.repaint();
    }

    private int humanColor() { return humanAsBlack ? BLACK : WHITE; }
    private int aiColor() { return 3-humanColor(); }
    private String owner(int c) {
        return (c==humanColor() ? "玩家" : "AI") + (c==BLACK ? "(黑)" : "(白)");
    }

    private void toggleFirst() {
        humanAsBlack = !humanAsBlack;
        reset();
    }

    private void reset() {
        abortAIAndCleanup();
        playerTimer.stop();
        for (int[] row : board) Arrays.fill(row, EMPTY);
        moves.clear();
        demoPaused = gameOver = false;
        firstColor = BLACK;
        currentColor = firstColor;
        history.startStopwatch();
        demoBtn.setText(demoMode ? "暂停演示" : "演示模式");
        aiTimerLabel.setText(gameMode == GameMode.PVE ? "AI: 待机" : "AI：已禁用");
        resumeTurn();
    }

    private void resumeTurn() {
        playerTimer.stop();
        boardPanel.repaint();
        playerTurn = !demoMode && !demoPaused && currentColor == humanColor();
        if (gameMode == GameMode.PVP) {
            updatePlayerTimerLabelForDifficulty();
            status.setText(currentColor == BLACK ? "轮到：黑方" : "轮到：白方");
        } else if (demoMode) {
            updatePlayerTimerLabelForDifficulty();
            status.setText(currentColor == BLACK ? "演示：黑方思考" : "演示：白方思考");
            aiMove();
        } else if (playerTurn) {
            status.setText("落子："+owner(humanColor()));
            startPlayerTimer();
            refreshPredictions();
        } else {
            status.setText(owner(aiColor())+" 思考中…");
            aiMove();
        }
    }

    private void commit(Point p, int color) {
        if (gameOver || color != currentColor || !onGrid(p.x,p.y) || board[p.x][p.y] != EMPTY) return;
        playerTimer.stop();
        board[p.x][p.y] = color;
        moves.add(new Point(p));
        ++turnStamp;
        currentColor = 3 - color;
        // AI 搜索通常很快，保留最近完成的预测线，直到对方实际落子。
        if (gameMode == GameMode.PVP || (!demoMode && color == humanColor()))
            betaPV = Collections.emptyList();
        boardPanel.repaint();
        boolean won = winAt(board, p.x, p.y, color);
        if (won || moves.size() == SIZE*SIZE) {
            clearPredictions();
            gameOver = true;
            String name = color == BLACK ? "黑方" : "白方";
            if (demoMode) name += "(AI)";
            else if (gameMode == GameMode.PVP) name += "(玩家)";
            else name = owner(color);
            status.setText(won ? name+"胜利" : "和棋");
            history.finishAndStore(copyBoard(), won ? name : "和棋", difficulty);
            stopDemoIfRunning();
        } else if (demoMode) {
            int stamp = turnStamp;
            demoDelay = new javax.swing.Timer(300, e -> {
                if (demoMode && stamp == turnStamp && !gameOver) resumeTurn();
            });
            demoDelay.setRepeats(false);
            demoDelay.start();
        } else resumeTurn();
    }

    private void undoOne() {
        if (moves.isEmpty()) return;
        int n = 1;
        if (gameMode == GameMode.PVE) {
            Point last = moves.get(moves.size()-1);
            // 电脑已应手才退两步；不单独撤掉电脑的首手。
            if (board[last.x][last.y] == aiColor()) n = 2;
            if (moves.size() < n) return;
        }
        abortAIAndCleanup();
        while (n-- > 0) {
            Point p = moves.remove(moves.size()-1);
            currentColor = board[p.x][p.y];
            board[p.x][p.y] = EMPTY;
        }
        gameOver = false;
        aiTimerLabel.setText(gameMode == GameMode.PVE ? "AI: 待机" : "AI：已禁用");
        resumeTurn();
    }

    private void toggleDemoMode() {
        if (gameOver) { demoMode = true; reset(); return; }
        abortAIAndCleanup();
        playerTimer.stop();
        demoMode = !demoMode;
        demoPaused = !demoMode;
        demoBtn.setText(demoMode ? "暂停演示" : "继续演示");
        if (demoMode) resumeTurn();
        else {
            status.setText("演示暂停（再次点击继续）");
            aiTimerLabel.setText("AI: 暂停");
        }
    }

    private void stopDemoIfRunning() {
        demoMode = demoPaused = false;
        demoBtn.setText("演示模式");
    }

    private void saveGame() {
        try (PrintWriter pw = new PrintWriter("gomoku_save.txt")) {
            // 无头坐标为玩家黑。旧 WHITE 表示电脑白先，新 AI_BLACK 表示电脑黑先。
            if (firstColor == WHITE) pw.println("WHITE");
            else if (gameMode==GameMode.PVE && !humanAsBlack) pw.println("AI_BLACK");
            for (Point p : moves) pw.println(p.x + " " + p.y);
            if (pw.checkError()) throw new java.io.IOException("写入失败");
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "保存失败: " + ex.getMessage());
            return;
        }
        JOptionPane.showMessageDialog(this, "棋局已保存");
    }

    private void loadGame() {
        // 先在临时棋盘校验整个存档，损坏的文件不会覆盖当前对局。
        int[][] snap = new int[SIZE][SIZE];
        List<Point> path = new ArrayList<>();
        int first = BLACK, next, winner = EMPTY;
        boolean computerBlack=false;
        try (Scanner sc = new Scanner(new File("gomoku_save.txt"))) {
            if (sc.hasNext("WHITE")) { sc.next(); first = WHITE; }
            else if (sc.hasNext("AI_BLACK")) { sc.next(); computerBlack=true; }
            next = first;
            while (sc.hasNext()) {
                int x = sc.nextInt(), y = sc.nextInt();
                if (!onGrid(x,y) || snap[x][y] != EMPTY || winner != EMPTY)
                    throw new IllegalArgumentException("第 " + (path.size()+1) + " 手不合法");
                snap[x][y] = next;
                path.add(new Point(x,y));
                if (winAt(snap,x,y,next)) winner = next;
                next = 3-next;
            }
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "读取失败: " + ex);
            return;
        }
        abortAIAndCleanup();
        stopDemoIfRunning();
        playerTimer.stop();
        firstColor = first;
        if (gameMode == GameMode.PVE) humanAsBlack = !computerBlack;
        currentColor = next;
        for (int i=0; i<SIZE; ++i) System.arraycopy(snap[i],0,board[i],0,SIZE);
        moves.clear();
        moves.addAll(path);
        history.startStopwatch();
        gameOver = winner != EMPTY || moves.size() == SIZE*SIZE;
        aiTimerLabel.setText(gameMode == GameMode.PVE ? "AI: 待机" : "AI：已禁用");
        boardPanel.repaint();
        if (!gameOver) resumeTurn();
        else status.setText(winner == EMPTY ? "和棋" : gameMode==GameMode.PVE ?
                owner(winner)+"胜利" : winner == BLACK ? "黑方胜利" : "白方胜利");
    }

    // 玩家思考期间预演几个独立的下一回合。只接受 225 格完全一致、
    // 轮到相同 AI 方、同模式同预算的任务，未命中时走原始冷启动路径。
    static final class Prediction {
        final int[][] position;
        final boolean extended;
        final AtomicBoolean request=new AtomicBoolean();
        volatile List<Point> line=Collections.emptyList();
        final java.util.concurrent.FutureTask<Point> task;
        final int ai;
        Prediction(int[][] board,int p,boolean extended,int ai) {
            this.ai=ai;
            this.extended=extended;
            position=new int[SIZE][];
            for (int i=0;i<SIZE;i++) position[i]=board[i].clone();
            position[p/SIZE][p%SIZE]=3-ai;
            task=new java.util.concurrent.FutureTask<>(()->{
                if (Thread.currentThread().isInterrupted()) return null;
                Engine e=new Engine(position,2,EngineMode.MIXED_V12,extended,request);
                long end=System.nanoTime()+(extended ? LONG_AI_SEC : AI_TIME_SEC)*1_000_000_000L;
                return e.choose(ai,end,pv->line=pv);
            });
            launch(task,"JS9-ponder-"+p);
        }
        void cancel() { request.set(true); task.cancel(true); }
        boolean matches(int[][] b,int side,int level,EngineMode mode,boolean longGame) {
            return side==ai && level==2 && mode==EngineMode.MIXED_V12 &&
                    longGame==extended && !task.isCancelled() && Arrays.deepEquals(position,b);
        }
    }

    static List<Prediction> predict(int[][] b,int preferred,boolean extended,int count,List<Prediction> old,int ai) {
        List<Prediction> jobs=new ArrayList<>();
        Engine e=new Engine(b,2,EngineMode.MIXED_V12,extended,null,true);
        if (e.find(3-ai,Engine.FIVE)>=0) {
            for (Prediction job:old) job.cancel();
            return jobs;
        }
        int forced=e.find(ai,Engine.FIVE);
        if (forced>=0) preferred=forced;
        else for (int p=0;p<Engine.N;p++) if (e.stones[p]==0 && e.neighbors[p]!=0)
            e.hard.rootBonus[p]=e.hard.afterMove(3-ai,p);
        int n=e.generate(3-ai,0,1,preferred,false);
        for (int i=-1;i<n && jobs.size()<count;i++) {
            int p=i<0 ? preferred : e.order[0][i];
            if (p<0 || p>=Engine.N || e.stones[p]!=0 || (i>=0 && p==preferred)) continue;
            Prediction reuse=null;
            b[p/SIZE][p%SIZE]=3-ai;
            for (Prediction job:old) if (job.matches(b,ai,2,EngineMode.MIXED_V12,extended)) {
                reuse=job;
                break;
            }
            b[p/SIZE][p%SIZE]=EMPTY;
            jobs.add(reuse!=null ? reuse : new Prediction(b,p,extended,ai));
        }
        for (Prediction job:old) if (!jobs.contains(job)) job.cancel();
        return jobs;
    }

    // EDT 定时器只在主线首着变化时更新预演。预演引擎自身不会递归创建下一轮预演。
    private int predictedMove=-1;
    private void anticipate() {
        if (!PARALLEL || !ponderBox.isSelected() || !activeHard || timed || demoMode ||
                gameMode!=GameMode.PVE || engineMode!=EngineMode.MIXED_V12 || difficulty!=2 ||
                currentColor!=aiColor() || moveRequest==null || moveRequest.get() || betaPV.isEmpty() ||
                System.nanoTime()-thoughtStart<2_000_000_000L) return;
        int count=Math.min(4,Runtime.getRuntime().availableProcessors()/4);
        if (count<2) return;
        Point first=betaPV.get(0);
        int key=first.x*SIZE+first.y;
        if (key==predictedMove || pInvalid(first)) return;
        predictedMove=key;
        int[][] b=copyBoard();
        b[first.x][first.y]=aiColor();
        if (winAt(b,first.x,first.y,aiColor())) { clearPredictions(); return; }
        int preferred=betaPV.size()>1 ? betaPV.get(1).x*SIZE+betaPV.get(1).y : -1;
        predictions=predict(b,preferred,true,count,predictions,aiColor());
    }

    private final JCheckBox ponderBox=new JCheckBox("后台预思考",PARALLEL);
    private List<Prediction> predictions=Collections.emptyList();
    private Prediction activePrediction;

    private void clearPredictions() {
        predictedMove=-1;
        for (Prediction job:predictions) job.cancel();
        predictions=Collections.emptyList();
    }

    private void refreshPredictions() {
        predictedMove=-1;
        if (gameMode==GameMode.PVE && playerTurn && !gameOver && !demoMode && !demoPaused && !aiThinking)
            status.setText("落子："+owner(humanColor()));
        if (!PARALLEL || !ponderBox.isSelected() || gameMode!=GameMode.PVE ||
                gameOver || demoMode || demoPaused || !playerTurn || aiThinking ||
                difficulty!=2 || engineMode!=EngineMode.MIXED_V12 || moves.size()<1) {
            clearPredictions();
            return;
        }
        int cpus=Runtime.getRuntime().availableProcessors();
        int count=Math.min(4,cpus/3);
        if (count==0) return;
        int preferred=-1;
        if (betaPV.size()>1 && moves.get(moves.size()-1).equals(betaPV.get(0))) {
            Point q=betaPV.get(1);
            preferred=q.x*SIZE+q.y;
        }
        predictions=predict(copyBoard(),preferred,!timed,count,predictions,aiColor());
        if (!predictions.isEmpty()) status.setText(owner(humanColor())+" · 预思考"+predictions.size()+"路");
    }

    private Prediction takePrediction(int[][] b,int side,int level,EngineMode mode,boolean extended) {
        Prediction hit=null;
        for (Prediction job:predictions) {
            if (hit==null && !demoMode && job.matches(b,side,level,mode,extended)) hit=job;
            else job.cancel();
        }
        predictions=Collections.emptyList();
        return hit;
    }

    private void aiMove() {
        if (aiThinking || gameOver || demoPaused) return;
        final int stamp = turnStamp, side = currentColor, level = difficulty;
        final EngineMode mode = engineMode;
        final int[][] position = copyBoard();
        final long start = System.nanoTime();
        final boolean extended = !timed && level==2;
        final long until=start+(extended ? LONG_AI_SEC : AI_TIME_SEC)*1_000_000_000L;
        final Prediction hit=takePrediction(position,side,level,mode,extended);
        activePrediction=hit;
        final AtomicBoolean request=hit==null ? new AtomicBoolean() : hit.request;
        moveRequest=request;
        activeHard=level==2;
        thoughtStart=start;
        aiThinking = true;
        playNowBtn.setEnabled(true);
        thinkingDisplay.start();
        betaPV = Collections.emptyList();
        updatePlayerTimerLabelForDifficulty();
        showThinkingTime();
        worker = new SwingWorker<Point,List<Point>>() {
            @Override protected Point doInBackground() {
                if (hit!=null) {
                    try {
                        while (!isCancelled()) {
                            try {
                                Point result=hit.task.get(120,java.util.concurrent.TimeUnit.MILLISECONDS);
                                if (result!=null) { publish(hit.line); return result; }
                                break;
                            } catch (java.util.concurrent.TimeoutException waiting) {
                                if (!hit.line.isEmpty()) publish(hit.line);
                            }
                        }
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        return null;
                    } catch (java.util.concurrent.ExecutionException | java.util.concurrent.CancellationException ex) {
                        // 后台任务失败时使用正式棋盘重算。
                    }
                    if (isCancelled()) return null;
                }
                Engine engine = new Engine(position, level, mode, extended, request);
                return engine.choose(side, until, pv -> publish(pv));
            }
            @Override protected void process(List<List<Point>> chunks) {
                if (stamp != turnStamp || isCancelled() || !aiThinking) return;
                betaPV = chunks.get(chunks.size()-1);
                if (showBetaOverlay) boardPanel.repaint();
            }
            @Override protected void done() {
                if (isCancelled() || stamp != turnStamp || worker != this) return;
                worker = null;
                finishThinking();
                Point p;
                try {
                    p = get();
                } catch (Exception ex) {
                    ex.printStackTrace();
                    p = null;
                }
                if (pInvalid(p)) {
                    // 最后护栏：即使搜索异常也不覆盖已有棋子。
                    for (int x=0; x<SIZE && pInvalid(p); x++)
                        for (int y=0; y<SIZE; y++) if (board[x][y] == EMPTY) { p = new Point(x,y); break; }
                }
                if (hit!=null && !hit.line.isEmpty()) betaPV=hit.line;
                aiTimerLabel.setText(String.format(hit==null ? "AI: %.2f 秒" : "预思考命中 · 等待 %.2f 秒",
                        (System.nanoTime()-start)/1e9));
                if (!pInvalid(p)) {
                    if (betaPV.isEmpty() || !betaPV.get(0).equals(p))
                        betaPV = Collections.singletonList(new Point(p));
                    commit(p,side);
                }
            }
        };
        worker.execute();
    }

    private boolean pInvalid(Point p) {
        return p == null || !onGrid(p.x,p.y) || board[p.x][p.y] != EMPTY;
    }
    private static boolean onGrid(int x,int y) {
        return x>=0 && y>=0 && x<SIZE && y<SIZE;
    }
    private static boolean winAt(int[][] grid,int x,int y,int color) {
        for (int[] dir : DIRS) {
            int length = 1;
            for (int sign : new int[]{-1,1}) {
                int dx = dir[0]*sign, dy = dir[1]*sign;
                for (int i=x+dx,j=y+dy; onGrid(i,j) && grid[i][j]==color; i+=dx,j+=dy)
                    ++length;
            }
            if (length >= 5) return true;
        }
        return false;
    }

    // ===== 计时 =====
    private void finishThinking() {
        aiThinking=false;
        activePrediction=null;
        thinkingDisplay.stop();
        moveRequest=null;
        playNowBtn.setEnabled(false);
    }

    private void showThinkingTime() {
        if (!aiThinking) return;
        anticipate();
        String state=moveRequest!=null && moveRequest.get() ? "准备落子" :
                activePrediction!=null ? "预思考命中" : activeHard && !timed ? "长考中" : "思考中";
        aiTimerLabel.setText(String.format("AI %s · %.1f 秒",state,(System.nanoTime()-thoughtStart)/1e9));
    }

    private void toggleClock() {
        if (gameMode!=GameMode.PVE) return;
        timed=!timed;
        clockBtn.setText(timed ? "关闭计时" : "开启计时");
        playerTimer.stop();
        updatePlayerTimerLabelForDifficulty();
        if (gameOver || demoPaused) return;
        if (aiThinking && activeHard) {
            // 用同一盘面重算，并令旧 worker 的 process/done 全部失效。
            abortAIAndCleanup();
            aiMove();
        } else if (playerTurn && !demoMode && !aiThinking) {
            startPlayerTimer();
            refreshPredictions();
        }
    }

    private void updatePlayerTimerLabelForDifficulty() {
        playerTimerLabel.setForeground(new Color(30,30,30));
        if (gameMode!=GameMode.PVE) {
            playerTimerLabel.setText("PVP：无计时");
        } else if (!timed || demoMode || demoPaused || PLAYER_TIME_SEC[difficulty]==Integer.MAX_VALUE) {
            playerTimerLabel.setText("玩家计时: ∞");
        } else {
            playerTimerLabel.setText("玩家计时: " + PLAYER_TIME_SEC[difficulty] + "s");
        }
    }
    private void startPlayerTimer() {
        if (gameMode != GameMode.PVE) return;
        int secs = PLAYER_TIME_SEC[difficulty];
        if (!timed || secs == Integer.MAX_VALUE) {
            playerTimer.stop();
            updatePlayerTimerLabelForDifficulty();
            return;
        }
        playerDeadlineMillis = System.currentTimeMillis() + secs * 1000L;
        playerTimer.start();
        onPlayerTick();
    }
    private void onPlayerTick() {
        if (!timed || !playerTimer.isRunning() || gameMode != GameMode.PVE || !playerTurn || gameOver || demoMode || demoPaused) {
            playerTimer.stop(); return;
        }
        long remain = playerDeadlineMillis - System.currentTimeMillis();
        if (remain <= 0) {
            playerTimer.stop();
            gameOver = true;
            clearPredictions();
            status.setText("超时，"+owner(aiColor())+"胜利");
            history.finishAndStore(copyBoard(), owner(aiColor()), difficulty);
            boardPanel.repaint();
            return;
        }
        double s = remain / 1000.0;
        playerTimerLabel.setText(String.format("玩家计时: %.1fs", s));
        playerTimerLabel.setForeground(s <= 5.0 ? Color.RED : new Color(30, 30, 30));
    }

    private int[][] copyBoard() {
        int[][] snap = new int[SIZE][SIZE];
        for (int i = 0; i < SIZE; i++) snap[i] = Arrays.copyOf(board[i], SIZE);
        return snap;
    }

    // ===== 棋盘面板（动态几何 + Beta 叠加） =====
    private class BoardPanel extends JPanel {
        BoardPanel() {
            setBackground(new Color(238,197,120));
            addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) {
                    if (gameOver || demoMode || demoPaused || aiThinking) return;
                    Point p = posToCell(e.getX(), e.getY());
                    if (p != null && (gameMode == GameMode.PVP || playerTurn)) commit(p, currentColor);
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

            int[][] drawBoard = board;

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

    /**
     * 行形查表：假设中心落本方子，另八格以 0/1/2 三进制编码。
     * 盘外视为封堵。取所有穿过中心的五格窗口，按空点去重而不是按窗口数算杀。
     * 因为四条线只有中心重合，各方向的成五点数可以直接相加。
     */
    static final class Patterns {
        static final int N = SIZE*SIZE;
        static final int FIVE = 1<<20, FOUR = 1<<14, THREE = 1<<10;
        static final int[][] table = new int[3][6561];
        // 在假设落点之外，还差一个子成五的所有位置（9 位局部掩码）。
        static final short[][] finish = new short[3][6561];
        static final int[][] initial = new int[4][N];
        static final int[][] affected = new int[N][], delta = new int[N][], near = new int[N][];
        static final long[][] random = new long[3][N];
        static final long whiteTurn;
        static {
            Random rng = new Random(0x1202C0DEL);
            whiteTurn = rng.nextLong();
            for (int side=1; side<=2; side++)
                for (int k=0; k<6561; k++) table[side][k] = line(k,side);
            for (int p=0; p<N; p++) {
                int x=p/SIZE, y=p%SIZE;
                random[1][p]=rng.nextLong();
                random[2][p]=rng.nextLong();
                int[] cells=new int[32], factors=new int[32], region=new int[24];
                int n=0, m=0;
                for (int d=0; d<4; d++) {
                    int factor=1;
                    for (int i=-4; i<=4; i++) {
                        if (i==0) continue;
                        int dx=i*DIRS[d][0], dy=i*DIRS[d][1];
                        // 盘外编码单独处理：黑方视其为白，白方视其为黑。
                        if (!onGrid(x+dx,y+dy)) initial[d][p] += factor;
                        if (onGrid(x-dx,y-dy)) {
                            cells[n]=d*N+(x-dx)*SIZE+y-dy;
                            factors[n++]=factor;
                        }
                        factor*=3;
                    }
                }
                for (int i=x-2; i<=x+2; i++) for (int j=y-2; j<=y+2; j++)
                    if (onGrid(i,j) && (i!=x || j!=y)) region[m++]=i*SIZE+j;
                affected[p]=Arrays.copyOf(cells,n);
                delta[p]=Arrays.copyOf(factors,n);
                near[p]=Arrays.copyOf(region,m);
            }
        }

        private static int line(int code, int side) {
            int original=code, own=1<<4, blocked=0;
            for (int i=0; i<9; i++) {
                if (i==4) continue;
                int v=code%3;
                code/=3;
                if (v==side) own |= 1<<i;
                else if (v!=0) blocked |= 1<<i;
            }
            int wins=0, weight=0;
            for (int k=0;k<5;k++) {
                int mask=31<<k;
                if ((blocked & mask)!=0) continue;
                int empty=mask & ~own;
                switch (Integer.bitCount(empty)) {
                    case 0: return FIVE;
                    case 1: wins |= empty; break;
                    case 2: weight+=16; break; // 包括眠三
                    case 3: weight+=4; break;
                    default: weight++; break;
                }
            }
            if (wins!=0) {
                finish[side][original]=(short)wins;
                return FOUR*Integer.bitCount(wins)+weight;
            }
            // 活三必须能用一手造出两端都空的连续四，包含 XX.X 与 X.XX。
            for (int k=1;k<=4;k++) {
                int body=15<<k, ends=(1<<(k-1)) | (1<<(k+4));
                if ((body & blocked)==0 && (ends & (own|blocked))==0
                        && Integer.bitCount(own & body)==3) return THREE+weight;
            }
            return weight;
        }
    }

    /** 每手独占一份搜索状态。p=x*SIZE+y；-1 表示无着法。 */
    static final class Engine {
        static final int N=Patterns.N, CENTER=N/2;
        static final int FIVE=Patterns.FIVE, FOUR=Patterns.FOUR, THREE=Patterns.THREE;
        static final int INF=1_100_000_000, MATE=1_000_000_000;
        static final int LIMIT=48, MAX_MOVES=32;
        static final int EXACT=1, LOWER=2, UPPER=3;
        // 深度、上下界、胜负距离只保存在本次搜索中。跨根仅给出着法提示。
        // 用下标保存键的低位，其余位与深度和着法组成一个原子写入的 long。
        static final class Hints {
            static final int MASK=(1<<20)-1;
            static final java.util.concurrent.atomic.AtomicLongArray entries=
                    new java.util.concurrent.atomic.AtomicLongArray(MASK+1);
            static int get(long key) {
                long data=entries.get((int)key&MASK);
                if (((data^key)&~(long)MASK)!=0) return -1;
                return (int)(data&255)-1;
            }
            static void put(long key,int depth,int move) {
                int slot=(int)key&MASK;
                long old=entries.get(slot);
                if (((old^key)&~(long)MASK)==0 && ((old>>>8)&31)>depth) return;
                entries.compareAndSet(slot,old,(key&~(long)MASK)|((long)depth<<8)|(move+1));
            }
        }
        final boolean share;
        final int mask;
        long ttHits,hintHits,qCuts;
        // 静态搜索只复用同一局面、同一剩余强制深度的界。与正深度表隔离。
        final long[] qKey, qData;
        volatile int attackWin=-1;
        static final boolean STATS=Boolean.getBoolean("gomoku.stats");

        final Hard hard;
        final int level;
        final EngineMode mode;
        final int[] stones=new int[N], neighbors=new int[N];
        final int[] code=new int[4*N];
        final int[][] shape=new int[3][N];
        final int[] total=new int[3];
        // 225 位集合用于快速定位胜点、双杀和连续冲四；总分和集合均随落撤同步更新。
        final long[][] winning=new long[3][4], forks=new long[3][4], forcing=new long[3][4];
        final int[][] order, keys;
        final int[][] pv=new int[LIMIT][LIMIT], history=new int[3][N];
        final int[] length=new int[LIMIT], killer=new int[LIMIT];
        final long[] ttKey;
        final int[] ttValue,ttMove;
        final byte[] ttDepth,ttFlag;
        long hash, deadline, nodes;
        int used, completedDepth, vcfLeft;
        private static final class Timeout extends RuntimeException {
            Timeout(){ super(null,null,false,false); }
        }
        private final Timeout stop=new Timeout();

        final boolean longThink;
        final AtomicBoolean moveNow;

        Engine(int[][] board, int level, EngineMode mode) {
            this(board,level,mode,false,null);
        }

        Engine(int[][] board, int level, EngineMode mode, boolean extended,
               AtomicBoolean request) {
            this(board,level,mode,extended,request,false);
        }

        // 防杀复核和预判候选生成不运行 PVS，不分配其局部表。
        private Engine(int[][] board,int level,EngineMode mode,boolean extended,
                       AtomicBoolean request,boolean tacticalOnly) {
            longThink=extended && level==2;
            moveNow=request;
            this.level=level;
            this.mode=mode;
            boolean mixed=level==2 && mode==EngineMode.MIXED_V12;
            share=mixed && !Boolean.getBoolean("gomoku.localOnly");
            int size=tacticalOnly ? 0 : 1<<(mixed ? Math.max(16,Math.min(20,Integer.getInteger("gomoku.ttBits",longThink ? 19 : 18))) : 16);
            mask=size-1;
            int qm=mixed && !tacticalOnly ? Math.min(1<<18,size) : 0;
            qKey=new long[qm]; qData=new long[qm];
            ttKey=new long[size]; ttValue=new int[size]; ttMove=new int[size];
            ttDepth=new byte[size]; ttFlag=new byte[size];
            hard=level==2 ? new Hard() : null;
            int width=hard==null ? MAX_MOVES : N;
            order=new int[LIMIT][width];
            keys=new int[LIMIT][width];
            Arrays.fill(killer,-1);
            for (int p=0;p<N;p++) refresh(p);
            for (int p=0;p<N;p++) {
                int s=board[p/SIZE][p%SIZE];
                if (s!=EMPTY) fullChange(p,s);
            }
        }

        // 以空点的落子潜力作静态评估。终局独立判定，不依赖评分阈值。
        static int value(int t) {
            if (t>=FIVE) return 200000;
            if (t>=2*FOUR) return 32000;
            if (t>=FOUR+THREE) return 12000;
            if (t>=FOUR) return 2200 + t%THREE;
            if (t>=2*THREE) return 5500;
            if (t>=THREE) return 600 + t%THREE;
            return t;
        }

        private void refresh(int p) {
            for (int side=1; side<=2; side++) {
                int next=0, features=0;
                if (stones[p]==EMPTY) {
                    for (int d=0; d<4; d++) {
                        int k=code[d*N+p]+(3-side)*Patterns.initial[d][p];
                        next+=Patterns.table[side][k];
                        if (hard!=null) features+=Structure.lines[side][k];
                    }
                }
                if (hard!=null) hard.setFeatures(side,p,next,features);
                update(side,p,next);
            }
        }

        private void update(int side,int p,int next) {
            int old=shape[side][p];
            if (old==next) return;
            total[side]+=value(next)-value(old);
            shape[side][p]=next;
            int word=p>>>6;
            long bit=1L<<(p&63);
            if (hard!=null && (old>=THREE)!=(next>=THREE)) hard.attacks[side][word]^=bit;
            if ((old>=FOUR)!=(next>=FOUR)) forcing[side][word]^=bit;
            if ((old>=2*FOUR)!=(next>=2*FOUR)) forks[side][word]^=bit;
            if ((old>=FIVE)!=(next>=FIVE)) winning[side][word]^=bit;
        }

        // 正数落子、负数撤子。更新半径四以内的同线空点及半径二候选区。
        void change(int p,int signed) {
            if (hard==null) fullChange(p,signed);
            else hard.step(p,signed,false);
        }

        private void fullChange(int p,int signed) {
            assert signed>0 ? stones[p]==0 : stones[p]==-signed;
            int sign=signed>0 ? 1 : -1;
            stones[p]+=signed;
            used+=sign;
            hash^=Patterns.random[Math.abs(signed)][p];
            for (int q:Patterns.near[p]) neighbors[q]+=sign;
            refresh(p);
            int[] cells=Patterns.affected[p], delta=Patterns.delta[p];
            for (int i=0;i<cells.length;i++) {
                int k=cells[i], q=k%N;
                int prev=code[k], next=prev+signed*delta[i];
                code[k]=next;
                if (stones[q]!=0) continue;
                // q 与 p 只有一条公共线；其他三个方向完全不变。
                int edge=Patterns.initial[k/N][q];
                for (int c=1;c<=2;c++) {
                    int off=(3-c)*edge;
                    int[] table=Patterns.table[c];
                    int t=shape[c][q]+table[next+off]-table[prev+off];
                    if (hard!=null) {
                        int[] features=Structure.lines[c];
                        hard.setFeatures(c,q,t,hard.features[c][q]+features[next+off]-features[prev+off]);
                    }
                    update(c,q,t);
                }
            }
        }

        private void checkTime() {
            if (Thread.currentThread().isInterrupted() || (moveNow!=null && moveNow.get())
                    || attackWin>=0 || System.nanoTime()-deadline>=0) throw stop;
        }

        int find(int side,int min) {
            assert min==FIVE || min==2*FOUR || min==FOUR;
            long[] bits=min==FIVE ? winning[side] : min==2*FOUR ? forks[side] : forcing[side];
            for (int i=0;i<4;i++) if (bits[i]!=0) return i*64+Long.numberOfTrailingZeros(bits[i]);
            return -1;
        }

        private int priority(int p,int side) {
            int mine=shape[side][p], theirs=shape[3-side][p];
            int offense=value(mine), defense=value(theirs);
            int center=14-Math.abs(p/SIZE-7)-Math.abs(p%SIZE-7);
            int bonus=mine>=FOUR ? 420000 : 0;
            // 防守型难度也不降低必胜手优先级。
            return bonus + offense*(100+level*10) + defense*(115-level*10) + center;
        }

        // 保留排序后的前 cap 手；不会全盘排序，也不在搜索节点分配 Point。
        private int insert(int ply,int count,int cap,int p,int score) {
            int[] row=order[ply], ranks=keys[ply];
            if (count==cap && score<=ranks[cap-1]) return count;
            int i=Math.min(count,cap-1);
            while (i>0 && ranks[i-1]<score) {
                ranks[i]=ranks[i-1]; row[i]=row[i-1]; --i;
            }
            row[i]=p; ranks[i]=score;
            return Math.min(cap,count+1);
        }

        // 单个成五点必须堵。对方有造双杀的点时，允许同时消除威胁的旁堵，
        // 也允许自己先冲四抢先手；非强迫的眠三没有一票否决权。
        private int generate(int side,int ply,int depth,int hint,boolean forcingOnly) {
            int foe=3-side, block=find(foe,FIVE);
            if (block>=0) { order[ply][0]=block; return 1; }
            int danger=find(foe,2*FOUR);
            if (hard!=null) return hard.moves(side,ply,depth,hint,danger,forcingOnly);
            int cap=ply==0 ? 12+4*level : depth<=0 ? 5 : (ply<3 ? 8+2*level : 6+level);
            if (forcingOnly && danger<0 && find(side,FOUR)<0) return 0;
            int count=0;
            for (int p=0;p<N;p++) {
                if (stones[p]!=0 || neighbors[p]==0) continue;
                int mine=shape[side][p];
                if (danger>=0 && mine<FOUR) {
                    // 只有同线、距离不超过 4 的着法才可能破坏这个威胁。
                    int dx=Math.abs(p/SIZE-danger/SIZE), dy=Math.abs(p%SIZE-danger%SIZE);
                    if (Math.max(dx,dy)>4 || (dx!=0 && dy!=0 && dx!=dy)) continue;
                    change(p,side);
                    boolean unsafe=find(foe,2*FOUR)>=0;
                    change(p,-side);
                    if (unsafe) continue;
                } else if (forcingOnly && danger<0 && mine<FOUR) continue;
                int rank=priority(p,side)+Math.min(15000,history[side][p]);
                if (p==hint) rank+=100000000;
                else if (killer[ply]==p) rank+=18000;
                count=insert(ply,count,cap,p,rank);
            }
            return count;
        }

        // 专门搜索连续冲四。只在对手无直接胜点且唯一应手确实被迫时递归。
        // 未找到杀棋不代表无杀；节点预算只允许漏报，不能把未搜分支当胜局。
        private int vcf(int side,int ply,int left) {
            checkTime();
            ++nodes;
            if (--vcfLeft<0) return -1;
            int foe=3-side, win=find(side,FIVE);
            if (win>=0) return win;
            int forced=find(foe,FIVE);
            if (forced<0) {
                int fork=find(side,2*FOUR);
                if (fork>=0) return fork;
            }
            if (left==0) return -1;
            int n=0;
            for (int p=0;p<N;p++)
                if (shape[side][p]>=FOUR && (forced<0 || p==forced))
                    n=insert(ply,n,12,p,priority(p,side));
            for (int i=0;i<n && vcfLeft>0;i++) {
                int p=order[ply][i];
                change(p,side);
                try {
                    if (find(foe,FIVE)>=0) continue;
                    int q=find(side,FIVE);
                    if (q<0) continue;
                    change(q,foe);
                    try {
                        if (vcf(side,ply+1,left-1)>=0) return p;
                    } finally { change(q,-foe); }
                } finally { change(p,-side); }
            }
            return -1;
        }

        /**
         * 只在困难模式首次使用时建表。每个方向只计一次，以免把同线重叠窗口
         * 当成双威胁。每组 3 位，可直接累加四个方向。活二包括跳二，要求
         * 真能补成一个可继续造活四的三，边界和敌子不能充当空位。
         */
        private static final class Structure {
            static final int TWO=1, CLOSED=8, LIVE=64, RUSH=512, FLEX=4096;
            static final int[][] lines=new int[3][6561];
            static {
                for (int c=1;c<=2;c++) for (int k=0;k<6561;k++) {
                    int t=Patterns.table[c][k];
                    if (t>=FOUR) { lines[c][k]=RUSH; continue; }
                    if (t>=THREE) { lines[c][k]=LIVE; continue; }
                    int mine=16, enemy=0, code=k;
                    for (int i=0;i<9;i++) if (i!=4) {
                        int v=code%3;
                        code/=3;
                        if (v==c) mine|=1<<i;
                        else if (v!=0) enemy|=1<<i;
                    }
                    int extensions=0;
                    boolean closed=false;
                    for (int i=0;i<5;i++) {
                        int five=31<<i;
                        if ((five&enemy)==0 && Integer.bitCount(five&mine)==3) closed=true;
                        if (i==0) continue;
                        int body=15<<i, ends=(1<<(i-1))|(1<<(i+4));
                        if ((body&enemy)==0 && (ends&(mine|enemy))==0
                                && Integer.bitCount(body&mine)==2) extensions|=body&~mine;
                    }
                    lines[c][k]=closed ? CLOSED : extensions==0 ? 0 :
                            TWO+(Integer.bitCount(extensions)>2 ? FLEX : 0);
                }
            }

            // 低 32 位为棋形，高 32 位为特征。先分别解包再相减，避免借位。
            static final long[][] packed=new long[3][6561];
            static final int[] extra=new int[4*(FLEX+TWO)+1];
            static {
                for (int c=1;c<=2;c++) for (int k=0;k<6561;k++)
                    packed[c][k]=((long)lines[c][k]<<32)|Patterns.table[c][k];
                // 使用原公式生成只依赖特征的部分。无活三、冲四时另加 t。
                for (int f=0;f<extra.length;f++) extra[f]=potential(0,f);
            }

            // 同一落点向多条线延伸，尤其重视活三带活二、眠三带活二和双活二。
            static int potential(int t,int f) {
                int two=f&7, sleep=(f>>3)&7, live=(f>>6)&7, four=(f>>9)&7;
                int flex=f>>12;
                int base=t>=FIVE ? 200000 : t>=2*FOUR ? 30000 :
                        four>0 && live>0 ? 10800 : live>=2 ? 5400 :
                        four>0 ? 860 : live>0 ? 540 : t;
                return base + two*15 + flex*9 + sleep*24 + two*(two-1)*50
                        + two*sleep*74 + sleep*(sleep-1)*42
                        + (live+four)*(two*108+sleep*165);
            }
        }

        /** 困难模式独占。所有临时落子都与实际棋盘分离，超时由 finally 逐层撤回。 */
        private final class Hard {
            final int[][] features=new int[3][N], potential=new int[3][N];
            final int[] sums=new int[3];
            // 能在多个方向展开的安静落点，单独维护，以免全盘扫描。
            final long[][] setups=new long[3][4];
            final int[] rootBonus=new int[N], risk=new int[N];
            final int[] refutationMove=new int[N];
            int watch=-1;
            final boolean[] refuted=new boolean[N];
            final int[] examined=new int[N], previous=new int[LIMIT];
            final int[] stagedDepth=new int[N];
            int finished, previousCount;
            long extensions,shallowTries,deepTries,forcedTries;
            int shallowHits,deepHits,forcedHits;
            // VCT 每次进攻最多占两行 order，2 * MAX_ATTACKS 必须小于 LIMIT。
            static final int MAX_ATTACKS=21, PROOF_MASK=(1<<19)-1;
            // 分离于 PVS 的局面表。正数为已证明的进攻点 + 1，负数为已完整查过的层数。
            // 负数只可跳过同一搜索范围，绝不能证明该局面安全。
            long[] proofKey;
            short[] proofResult;
            int refutations, rootCount, opponentPlan=-1;
            long softEnd, hardEnd, turnEnd;
            static final int ATTACK=1, BOTH=2, BUILD=4, DEFEND=8, COMBO=16;
            // 这些缓冲仅在生成一层候选期间使用。递归前结果已复制到 order[ply]。
            final int[] pool=new int[N], flags=new int[N], ranks=new int[N], fill=new int[N];

            void setFeatures(int c,int p,int t,int f) {
                int score=t==0 ? 0 : t>=2*FOUR ? Structure.potential(t,f)
                        : Structure.extra[f]+(t<THREE ? t : 0);
                sums[c]+=score-potential[c][p];
                potential[c][p]=score;
                features[c][p]=f;
                long mask=1L<<(p&63);
                if (t<THREE && score>=115 && (f&7)+((f>>3)&7)>=2) setups[c][p>>>6]|=mask;
                else setups[c][p>>>6]&=~mask;
            }

            // 对双方采用相同的结构分，再给轮到落子的一方计入能实际兑现的先手。
            // 取最强两处威胁，限制同一棋形衍生的多个空点对先手分的影响。
            int evaluate(int side) {
                int foe=3-side, first=0, second=0;
                int block=find(foe,FIVE);
                if (block>=0) return sums[side]-sums[foe]+potential[foe][block]-1200;
                for (int w=0;w<4;w++) {
                    long bits=attacks[side][w];
                    while (bits!=0) {
                        int p=64*w+Long.numberOfTrailingZeros(bits);
                        bits&=bits-1;
                        int a=potential[side][p]+Math.min(800,potential[foe][p]/2);
                        if (a>first) { second=first; first=a; }
                        else if (a>second) second=a;
                    }
                }
                // 无直接强攻时，仅给最佳的多线布局点有限的先手分。
                if (first==0) for (int w=0;w<4;w++) {
                    long bits=setups[side][w];
                    while (bits!=0) {
                        int p=64*w+Long.numberOfTrailingZeros(bits);
                        bits&=bits-1;
                        first=Math.max(first,Math.min(140,(potential[side][p]+
                                Math.min(160,potential[foe][p])/2)/3));
                    }
                }
                return sums[side]-sums[foe]+first+second/3;
            }

            // 若攻方在 p 落子能造出两个以上成五点，守方要么占 p，要么占成五点，
            // 要么在别处反冲四。理由：从 p 到成五只差的那个空位以外，其余子都已落下。
            // 所有双杀点都得同时被解除。此处不用邻域、候选限宽或启发式剪枝。
            boolean covers(int attacker,int q) {
                for (int w=0;w<4;w++) {
                    long bits=forks[attacker][w];
                    while (bits!=0) {
                        int p=w*64+Long.numberOfTrailingZeros(bits);
                        bits&=bits-1;
                        if (p==q) continue;
                        if (shape[attacker][p]>=3*FOUR) return false;
                        int dx=q/SIZE-p/SIZE, dy=q%SIZE-p%SIZE;
                        int d=dx==0 ? 0 : dy==0 ? 1 : dx==dy ? 2 : dx==-dy ? 3 : -1;
                        int offset=dx==0 ? dy : dx;
                        if (d<0 || Math.abs(offset)>4) return false;
                        int k=code[d*N+p]+(3-attacker)*Patterns.initial[d][p];
                        if ((Patterns.finish[attacker][k] & (1<<(4+offset)))==0) return false;
                    }
                }
                return true;
            }

            int defense(int side,int ply,int q,int hint,boolean root,int count) {
                boolean counter=shape[side][q]>=FOUR;
                if (root && refuted[q] && refutations<rootCount) return count;
                if (!counter && !covers(3-side,q)) return count;
                int score=root ? potential[side][q]*110+potential[3-side][q]*99
                        : tacticalRank(shape[side][q])*110+tacticalRank(shape[3-side][q])*99;
                if (counter) score+=180000;
                if (root) score+=rootBonus[q];
                if (q==hint) score+=100000000;
                return insert(ply,count,N,q,score);
            }

            int defenses(int side,int ply,int p,int hint,boolean root) {
                int count=0, attacker=3-side;
                for (int w=0;w<4;w++) {
                    long bits=forcing[side][w];
                    while (bits!=0) {
                        int q=w*64+Long.numberOfTrailingZeros(bits);
                        bits&=bits-1;
                        count=defense(side,ply,q,hint,root,count);
                    }
                }
                if (shape[side][p]<FOUR) count=defense(side,ply,p,hint,root,count);
                if (shape[attacker][p]<3*FOUR) for (int d=0;d<4;d++) {
                    int k=code[d*N+p]+(3-attacker)*Patterns.initial[d][p];
                    int mask=Patterns.finish[attacker][k];
                    while (mask!=0) {
                        int offset=Integer.numberOfTrailingZeros(mask)-4;
                        mask&=mask-1;
                        int q=p+offset*(DIRS[d][0]*SIZE+DIRS[d][1]);
                        if (shape[side][q]<FOUR) count=defense(side,ply,q,hint,root,count);
                    }
                }
                return count;
            }

            // 对方冲四后我方只能挡一个点。比较交换前后的进攻集合，
            // 优先查新出现的活三、双威胁和交叉点，不能把原有攻点算作新增。
            // 快照仅在非递归的候选生成中使用。按交叉威胁分级，普通权重波动不算升级。
            final int[] beforeShape=new int[N];
            int stronger(int old,int now) {
                if (now>=2*FOUR && old<2*FOUR) return 3;
                if (now>=FOUR+THREE && old<FOUR+THREE) return 2;
                return now>=2*THREE && now<FOUR && old<2*THREE ? 1 : 0;
            }

            int rushLinks(int side,int p,int[] pair) {
                int foe=3-side, links=0, best=-1, value=0;
                System.arraycopy(shape[side],0,beforeShape,0,N);
                tacticalChange(p,side);
                try {
                    int q=find(side,FIVE);
                    if (q<0 || find(foe,FIVE)>=0) return 0;
                    tacticalChange(q,foe);
                    try {
                        if (find(foe,FIVE)>=0) return 0;
                        // 敌方被迫防守不会给我方新增进攻线。仅检查冲四落点影响的同线空位。
                        for (int k:Patterns.affected[p]) {
                            int r=k%N, t=shape[side][r], old=beforeShape[r];
                            if (t<THREE || (t>=FOUR && t<FOUR+THREE)) continue;
                            if (old>=THREE && stronger(old,t)==0) continue;
                            int merit=tacticalRank(t);
                            ++links;
                            if (merit>value || (merit==value && r<best)) { best=r; value=merit; }
                        }
                        if (best<0) return 0;
                        pair[0]=q; pair[1]=best;
                        return 240*links+Math.min(3600,value);
                    } finally { tacticalChange(q,-foe); }
                } finally { tacticalChange(p,-side); }
            }

            // 同一活三的两端，比较封堵后仍可借冲四转攻的路线。
            // 差值只参与候选排序。优先并行复核原排序靠前的直接防点。
            void compareBlocks(int side,int[] candidates) {
                int foe=3-side, low=Integer.MAX_VALUE, count=0;
                int[] pair=new int[2];
                for (int p:candidates) {
                    if (shape[side][p]>=FOUR) continue;
                    ++count;
                    change(p,side);
                    try {
                        for (int w=0;w<4;w++) {
                            long bits=forcing[foe][w];
                            while (bits!=0) {
                                int q=64*w+Long.numberOfTrailingZeros(bits);
                                bits&=bits-1;
                                risk[p]=Math.max(risk[p],rushLinks(foe,q,pair));
                            }
                        }
                    } finally { change(p,-side); }
                    low=Math.min(low,risk[p]);
                    if (watch<0) watch=p;
                }
                if (count<2) watch=-1;
                for (int p:candidates) if (shape[side][p]<FOUR) {
                    risk[p]=Math.min(1600,risk[p]-low);
                    rootBonus[p]-=risk[p]*140;
                    if (STATS) System.err.printf("JS9 block=%c%d risk=%d%n",65+p/SIZE,p%SIZE+1,risk[p]);
                }
            }

            // 只用于根排序。冲四后，原有且未增强的威胁不算新后续。
            // 还要比较对方被迫落子前后，是否新获成五、双杀或反冲四。
            int afterMove(int side,int p) {
                int foe=3-side, reply=-1;
                int before=sums[side]-sums[foe];
                boolean rush=shape[side][p]>=FOUR && shape[side][p]<2*FOUR;
                if (rush) {
                    System.arraycopy(shape[side],0,priorOwn,0,N);
                    System.arraycopy(shape[foe],0,priorFoe,0,N);
                }
                change(p,side);
                try {
                    if (find(foe,FIVE)>=0) return -5000000;
                    reply=find(side,FIVE);
                    if (reply>=0) change(reply,foe);
                    int gain=sums[side]-sums[foe]-before;
                    int top=0,next=0,counter=0;
                    for (int q=0;q<N;q++) {
                        int t=shape[side][q], u=shape[foe][q];
                        if (rush && u>=THREE && tacticalRank(u)>tacticalRank(priorFoe[q]))
                            counter=Math.max(counter,u>=2*FOUR ? 160000 : u>=FOUR ? 60000 : 18000);
                        if (t<THREE || (rush && tacticalRank(t)<=tacticalRank(priorOwn[q]))) continue;
                        int a=potential[side][q];
                        if (a>top) { next=top; top=a; }
                        else if (a>next) next=a;
                    }
                    int bonus=Math.max(-12000,Math.min(12000,gain))*18
                            +Math.min(9000,top+next/2)*22;
                    if (rush) {
                        if (top==0) bonus-=120000;
                        bonus-=counter;
                    }
                    if (find(foe,FIVE)>=0 && find(side,FIVE)<0) bonus-=260000;
                    return bonus;
                } finally {
                    if (reply>=0) change(reply,-foe);
                    change(p,-side);
                }
            }
            final int[] priorOwn=new int[N],priorFoe=new int[N];

            int reserve(int ply,int count,int size,int kind,int amount,int cap) {
                while (count<cap && amount-->0) {
                    int best=-1;
                    for (int i=0;i<size;i++) {
                        int p=pool[i];
                        if (flags[p]!=0 && (flags[p]&kind)!=0 && (best<0 || ranks[p]>ranks[best])) best=p;
                    }
                    if (best<0) break;
                    flags[best]=0;
                    count=insert(ply,count,cap,best,ranks[best]);
                }
                return count;
            }

            // 双向延伸的布局点在浅层保留名额，并避免在前两层被过早缩减。
            boolean junction(int side,int p) {
                int f=features[side][p];
                return (f&7)+((f>>3)&7)>=2 && ((f>>12)>0 || potential[3-side][p]>=100);
            }

            int rankMove(int side,int ply,int p,int hint,int a,int b,boolean root) {
                int own=potential[side][p], other=potential[3-side][p];
                int rank=own*110+other*99+Math.min(own,other)*56
                        + Math.min(22000,history[side][p]*4)
                        + 14-Math.abs(p/SIZE-7)-Math.abs(p%SIZE-7);
                if (a>=FOUR) rank+=48000;
                if (b>=2*THREE && b<FOUR) rank+=60000;
                if (p==hint) rank+=100000000;
                else if (p==killer[ply]) rank+=20000;
                if (root) rank+=rootBonus[p]+(p==opponentPlan ? 400000 : 0)
                        +Math.min(90000,buildRank[p]*56);
                return rank;
            }

            int moves(int side,int ply,int depth,int hint,int danger,boolean forcingOnly) {
                int foe=3-side, size=0, count=0;
                boolean root=ply==0, early=ply<3;
                int cap=root ? 32 : early ? 14 : ply<5 ? 10 : 8;
                if (danger>=0) return defenses(side,ply,danger,hint,root);
                // 早期多保留布点；深层新增的普通候选配合 LMR 浅搜。
                if (mode==EngineMode.MIXED_V12 && !forcingOnly) {
                    if (root) cap=40;
                    else if (early) cap=longThink ? 24 : 20;
                    else if (depth>=3) cap+=2;
                }
                // 先保留多线威胁、冲四及预防手，再给普通布局点保留最低名额。
                int protectedCount=0;
                // 按原来的格号升序枚举。深层强制着只可能来自本方冲四或活三集合。
                if (forcingOnly) {
                    long[] set=depth<=-2 ? forcing[side] : attacks[side];
                    for (int w=0;w<4;w++) for (long bits=set[w];bits!=0;bits&=bits-1) {
                        int p=64*w+Long.numberOfTrailingZeros(bits);
                        if (neighbors[p]==0) continue;
                        int a=shape[side][p], b=shape[foe][p];
                        if (a<2*THREE) continue;
                        count=insert(ply,count,N,p,rankMove(side,ply,p,hint,a,b,false));
                    }
                    return count;
                }
                for (int p=0;p<N;p++) {
                    if (stones[p]!=0 || neighbors[p]==0) continue;
                    if (root && refuted[p] && refutations<rootCount) continue;
                    int a=shape[side][p], b=shape[foe][p];
                    int own=potential[side][p], other=potential[foe][p];
                    int rank=rankMove(side,ply,p,hint,a,b,root);
                    if (a>=2*THREE || b>=2*THREE) {
                        count=insert(ply,count,N,p,rank);
                        protectedCount++;
                        continue;
                    }
                    int f=features[side][p], two=f&7, sleep=(f>>3)&7;
                    int kind=32; // 所有剩余点均可按总分补位。
                    if (a>=THREE) kind|=ATTACK;
                    if (b>=THREE) kind|=DEFEND;
                    if (own>=100 && other>=100) kind|=BOTH;
                    if (two+sleep>=2) kind|=BUILD;
                    if (mode==EngineMode.MIXED_V12 && early) {
                        if (junction(side,p) || junction(foe,p)) kind|=64;
                        if (root && buildRank[p]>0) kind|=128;
                    }
                    if (a>=THREE && two+sleep>0) kind|=COMBO;
                    flags[p]=kind;
                    ranks[p]=rank;
                    pool[size++]=p;
                }
                cap=Math.min(N,Math.max(cap,protectedCount+(root ? 16 : early ? 8 : 6)));
                // 先保留综合最高分和上一轮主线，再分配互不重复的专项名额。
                count=reserve(ply,count,size,-1,root ? 6 : 2,cap);
                if (mode==EngineMode.MIXED_V12 && early) {
                    if (root) count=reserve(ply,count,size,128,5,cap);
                    count=reserve(ply,count,size,64,root ? 3 : 2,cap);
                }
                count=reserve(ply,count,size,COMBO,root ? 4 : 1,cap);
                count=reserve(ply,count,size,DEFEND,root ? 5 : early ? 2 : 1,cap);
                count=reserve(ply,count,size,ATTACK,root ? 5 : early ? 2 : 1,cap);
                count=reserve(ply,count,size,BOTH,root ? 4 : 1,cap);
                count=reserve(ply,count,size,BUILD,root ? 6 : early ? 2 : 1,cap);
                // 固定专项名额后，一次扫描补齐剩余名额，不能挤掉已经保护的点。
                int keep=count, free=cap-keep, extra=0;
                if (free<=0) return count;
                for (int i=0;i<size;i++) {
                    int p=pool[i];
                    if (flags[p]==0) continue;
                    int j=extra, v=ranks[p];
                    if (j==free && v<=ranks[fill[j-1]]) continue;
                    if (j==free) --j;
                    else ++extra;
                    while (j>0 && ranks[fill[j-1]]<v) { fill[j]=fill[j-1]; --j; }
                    fill[j]=p;
                }
                for (int i=0;i<extra;i++) count=insert(ply,count,cap,fill[i],ranks[fill[i]]);
                return count;
            }

            // 纯战术分支只读写局面编码、棋形、威胁集合和哈希。
            // 这些分支不调用主搜索，不需要维护邻域、静态分或布局特征。
            final long[][] attacks=new long[3][4];

            void tacticalSet(int c,int p,int next) {
                int old=shape[c][p];
                shape[c][p]=next;
                if ((old|next)<THREE) return;
                int w=p>>>6;
                long bit=1L<<(p&63);
                if ((old>=THREE)!=(next>=THREE)) attacks[c][w]^=bit;
                if ((old>=FOUR)!=(next>=FOUR)) forcing[c][w]^=bit;
                if ((old>=2*FOUR)!=(next>=2*FOUR)) forks[c][w]^=bit;
                if ((old>=FIVE)!=(next>=FIVE)) winning[c][w]^=bit;
            }

            void tacticalChange(int p,int signed) { step(p,signed,true); }

            // 根盘用 fullChange 初始化。每层最多 1 个落点和 32 个同线点。
            // 战术分支仅保存编码与棋形。主搜索还要保存结构分、特征、布局点。
            // 只在同一线程内按后进先出顺序恢复，限时中断也由原有 finally 配对。
            private final int[][] trail=new int[LIMIT][33*8];
            private final long[][] oldSets=new long[LIMIT][8];
            private int top;

            void step(int p,int signed,boolean tactic) {
                assert signed>0 ? stones[p]==0 : stones[p]==-signed;
                hash^=Patterns.random[Math.abs(signed)][p];
                attackHash[Math.abs(signed)]^=Patterns.random[Math.abs(signed)][p];
                stones[p]+=signed;
                int[] cells=Patterns.affected[p], delta=Patterns.delta[p];
                int[] b=shape[1], w=shape[2], bf=features[1], wf=features[2];
                int[] bp=potential[1], wp=potential[2];
                if (signed<0) {
                    int[] log=trail[--top];
                    if (!tactic) {
                        used--;
                        for (int q:Patterns.near[p]) neighbors[q]--;
                        sums[1]=log[0]; sums[2]=log[7];
                        System.arraycopy(oldSets[top],0,setups[1],0,4);
                        System.arraycopy(oldSets[top],4,setups[2],0,4);
                    }
                    for (int i=cells.length;i>=0;i--) {
                        int j=i*8, q=p;
                        if (i!=0) {
                            int k=cells[i-1];
                            code[k]=log[j]; q=k%N;
                            if (stones[q]!=0) continue;
                        }
                        tacticalSet(1,q,log[j+3]);
                        tacticalSet(2,q,log[j+4]);
                        if (!tactic) {
                            bf[q]=log[j+1]; wf[q]=log[j+2];
                            bp[q]=log[j+5]; wp[q]=log[j+6];
                        }
                    }
                    return;
                }
                int[] log=trail[top++];
                log[3]=b[p]; log[4]=w[p];
                tacticalSet(1,p,0); tacticalSet(2,p,0);
                if (!tactic) {
                    used++;
                    for (int q:Patterns.near[p]) neighbors[q]++;
                    log[0]=sums[1]; log[1]=bf[p]; log[2]=wf[p]; log[7]=sums[2];
                    log[5]=bp[p]; log[6]=wp[p];
                    System.arraycopy(setups[1],0,oldSets[top-1],0,4);
                    System.arraycopy(setups[2],0,oldSets[top-1],4,4);
                    setFeatures(1,p,0,0); setFeatures(2,p,0,0);
                }
                long[] black=Structure.packed[1], white=Structure.packed[2];
                for (int i=0;i<cells.length;i++) {
                    int k=cells[i], q=k%N, prev=code[k], now=prev+signed*delta[i], j=(i+1)*8;
                    log[j]=prev; code[k]=now;
                    if (stones[q]!=0) continue;
                    int edge=Patterns.initial[k/N][q];
                    long a=black[prev+edge*2], x=black[now+edge*2];
                    long c=white[prev+edge], y=white[now+edge];
                    int t=b[q], u=w[q];
                    log[j+3]=t; log[j+4]=u;
                    int nt=t+(int)x-(int)a, nu=u+(int)y-(int)c;
                    if (t!=nt) tacticalSet(1,q,nt);
                    if (u!=nu) tacticalSet(2,q,nu);
                    if (!tactic) {
                        log[j+1]=bf[q]; log[j+2]=wf[q]; log[j+5]=bp[q]; log[j+6]=wp[q];
                        if (x!=a) setFeatures(1,q,nt,bf[q]+(int)(x>>>32)-(int)(a>>>32));
                        if (y!=c) setFeatures(2,q,nu,wf[q]+(int)(y>>>32)-(int)(c>>>32));
                    }
                }
            }

            int tacticalRank(int t) {
                if (t>=2*FOUR) return 30000;
                if (t>=FOUR+THREE) return 10800;
                if (t>=FOUR) return 1160+t%THREE;
                if (t>=2*THREE) return 5400;
                return t>=THREE ? 540+t%THREE : t;
            }

            // 威胁搜索：攻方枚举所有活三和冲四，也允许被迫封堵后保留已有进攻。
            // 每一层守方都要逐一验证，包含远处反冲四。攻守各占一行临时走法表。
            int vct(int side,int ply,int left) {
                if (nodes>=branchLimit) throw branchStop;
                checkTime();
                ++nodes;
                int foe=3-side, win=find(side,FIVE);
                if (win>=0) return win;
                int forced=find(foe,FIVE);
                if (forced<0) {
                    int fork=find(side,2*FOUR);
                    if (fork>=0) return fork;
                }
                if (left<=0) return -1;
                long key=hash^(side==WHITE ? Patterns.whiteTurn : 0);
                int guideSlot=(int)attackHash[side]&65535;
                if (narrow) key^=0xecc0d70f701d1227L;
                int slot=(int)(key^(key>>>32))&PROOF_MASK;
                if (proofKey[slot]==key) {
                    int result=proofResult[slot];
                    if (result>0) return result-1;
                    if (result<=-left) return -1;
                }
                int n=0;
                if (forced>=0) order[ply][n++]=forced;
                else for (int w=0;w<4;w++) {
                    long bits=attacks[side][w];
                    while (bits!=0) {
                        int p=w*64+Long.numberOfTrailingZeros(bits);
                        bits&=bits-1;
                        int score=tacticalRank(shape[side][p])+Math.min(500,tacticalRank(shape[foe][p])/4);
                        if (narrow && guide[guideSlot]==p+1) score+=40000;
                        n=insert(ply,n,N,p,score);
                    }
                }
                for (int i=0;i<n;i++) {
                    int p=order[ply][i];
                    tacticalChange(p,side);
                    boolean won;
                    try {
                        // 快搜仅缩减攻方低排位分支，守方始终完整。
                        int cost=narrow && forced<0 ? (i==0 ? 1 : i==1 ? 3 : i==2 ? 5 : 8) : 1;
                        won=allRepliesLose(side,ply+1,left-cost);
                    } finally { tacticalChange(p,-side); }
                    if (won) {
                        proofKey[slot]=key;
                        proofResult[slot]=(short)(p+1);
                        guide[guideSlot]=(short)(p+1);
                        return p;
                    }
                }
                // 超时通过异常直接退出，未完成的父节点无法写入此处。
                if (proofResult[slot]<=0) {
                    proofKey[slot]=key;
                    proofResult[slot]=(short)-left;
                }
                return -1;
            }

            boolean allRepliesLose(int side,int ply,int left) {
                int foe=3-side;
                if (find(foe,FIVE)>=0) return false;
                int q=find(side,FIVE), n;
                if (q>=0) {
                    order[ply][0]=q;
                    n=1;
                } else {
                    int fork=find(side,2*FOUR);
                    if (fork<0) return false;
                    n=defenses(foe,ply,fork,-1,false);
                }
                for (int i=0;i<n;i++) {
                    q=order[ply][i];
                    tacticalChange(q,foe);
                    try {
                        if (vct(side,ply+1,left)<0) return false;
                    } finally { tacticalChange(q,-foe); }
                }
                return true;
            }

            void ensureProofTable() {
                if (proofKey==null) {
                    proofKey=new long[PROOF_MASK+1];
                    proofResult=new short[PROOF_MASK+1];
                }
            }

            int prove(int side,int maxAttacks,long millis,boolean useVCF) {
                finished=0;
                if (millis<=0) return -1;
                long saved=deadline, now=System.nanoTime();
                deadline=now+Math.min(saved-now,millis*1_000_000L);
                try {
                    checkTime();
                    ensureProofTable();
                    if (useVCF) {
                        vcfLeft=10000;
                        int forced=vcf(side,0,12);
                        if (forced>=0) return forced;
                    }
                    // 完整落子与战术落子共用 attacks，退出时由回滚恢复。
                    for (int d=1;d<=Math.min(MAX_ATTACKS,maxAttacks);d++) {
                        int p=vct(side,0,d);
                        if (p>=0) return p;
                        finished=d;
                    }
                } catch (Timeout incomplete) {
                    // 未完成的层不计入 finished。根搜索可以在最后复核时继续加深。
                } finally { deadline=saved; }
                return -1;
            }

            // 分阶段验证。所有试探只修改战术增量状态，和 PVS 的局面表分开。
            // VCT 用 order[0..42]；跨阶段的走法及应手另存，以免递归覆盖父层。
            final int[][] stageMoves=new int[18][N], stageRanks=new int[18][N];
            final int[] buildRank=new int[N];
            int verifiedReplies;
            int lastProof=-1;
            long layerStarted, unfinishedNanos;
            boolean planTimeout;
            long branchLimit=Long.MAX_VALUE;
            // 按攻方子集记住有效攻击，仅改变次序。守方棋形变化时仍逐一验证。
            final long[] attackHash=new long[3];
            final short[] guide=new short[65536];
            boolean narrow, multiStage;
            final Timeout branchStop=new Timeout();
            int stageInsert(int row,int n,int cap,int p,int value) {
                int[] m=stageMoves[row], r=stageRanks[row];
                if (n==cap && value<=r[n-1]) return n;
                int i=Math.min(n,cap-1);
                while (i>0 && r[i-1]<value) { m[i]=m[i-1]; r[i]=r[i-1]; --i; }
                m[i]=p; r[i]=value;
                return Math.min(n+1,cap);
            }

            // 每个候选有独立节点上限，未做完的父节点不会进入证明表。
            int quick(int side,int depth,int cap) {
                long saved=branchLimit;
                branchLimit=Math.min(saved,nodes+cap);
                try {
                    int limit=Math.min(depth,(LIMIT-top-1)/2);
                    if (limit>=7) {
                        narrow=true;
                        try {
                            for (int budget=8;budget<=Math.min(2*limit, (LIMIT-top-1)/2);budget+=3) {
                                int r=vct(side,0,budget);
                                if (r>=0) return r;
                            }
                        } finally { narrow=false; }
                    }
                    for (int d=2;d<limit;d+=multiStage ? 3 : d<6 ? 2 : 1) {
                        int p=vct(side,0,d);
                        if (p>=0) return p;
                    }
                    return vct(side,0,limit);
                } catch (Timeout ex) {
                    if (ex!=branchStop || nodes>=saved) throw ex;
                    return -1;
                } finally { branchLimit=saved; }
            }

            // 用实际新增的冲四点和活三点排序。只限制攻方可尝试的方案数。
            int plans(int side,int row,int cap,boolean root) {
                int n=0,foe=3-side;
                // p 对 q 的影响只在一条线上。直接计算己方该方向的增量，免去全盘落撤。
                int[] lines=Patterns.table[side], own=shape[side];
                for (int p=0;p<N;p++) {
                    int t=own[p];
                    if (stones[p]!=0 || t>=THREE || t<4) continue;
                    int fours=0,threats=0,upgrades=0;
                    int[] cells=Patterns.affected[p], steps=Patterns.delta[p];
                    for (int i=0;i<cells.length;i++) {
                        int k=cells[i], q=k%N;
                        if (stones[q]!=0) continue;
                        int prev=code[k]+(3-side)*Patterns.initial[k/N][q];
                        int old=own[q], now=old+lines[prev+side*steps[i]]-lines[prev];
                        if (now<THREE) continue;
                        if (now>=FOUR && old<FOUR) ++fours;
                        if (old<THREE) ++threats;
                        else if (now>=FOUR+THREE) upgrades+=stronger(old,now);
                    }
                    // 中继点保留原本的多线布局次序，双升级另给优先级。
                    if (!root && upgrades<4) upgrades=0;
                    if (upgrades==0 && (t<12 || threats<2)) continue;
                    int rank=350*fours+90*threats+t+Math.min(350,shape[foe][p])+(upgrades>=4 ? 2500 : upgrades*260);
                    if (shape[foe][p]>=THREE && fours==0 && threats>=3) rank+=1050;
                    if (root) {
                        rank+=potential[side][p]-t+Math.min(350,potential[foe][p])-Math.min(350,shape[foe][p]);
                        if (top==0) buildRank[p]=rank;
                    }
                    n=stageInsert(row,n,cap,p,rank);
                }
                return n;
            }

            // 落下进攻子后。若对手能立刻成五，当前方案失败。若己方没有直接威胁，
            // 先假设对手停一手检查后续，再对全部空点逐一验证，包括远端反冲四。
            boolean follow(int side,int row,int depth,int bridges,int tempo,boolean root) {
                checkTime();
                int foe=3-side;
                if (find(foe,FIVE)>=0 || row>=stageMoves.length-1 || top>=LIMIT-3) return false;
                int block=find(side,FIVE), fork=find(side,2*FOUR), n=0;
                boolean quiet=block<0 && fork<0;
                if (block>=0) { stageMoves[row][0]=block; n=1; }
                else if (fork>=0) {
                    n=defenses(foe,0,fork,-1,false);
                    System.arraycopy(order[0],0,stageMoves[row],0,n);
                } else {
                    if (bridges<=0) return false;
                    int trial=quick(side,Math.min(7,depth),32000);
                    if (trial<0) return false;
                    --bridges;
                    for (int q=0;q<N;q++) if (stones[q]==0) {
                        int rank=tacticalRank(shape[foe][q])*2+tacticalRank(shape[side][q]);
                        if (q==trial) rank+=2000;
                        n=stageInsert(row,n,N,q,rank);
                    }
                    if (n==0) return false;
                }
                for (int j=0;j<n;j++) {
                    int q=stageMoves[row][j];
                    tacticalChange(q,foe);
                    boolean ok;
                    try {
                        int force=find(foe,FIVE);
                        if (find(side,FIVE)>=0) ok=true;
                        else if (force>=0) {
                            // 对方反冲四时必须先防。若挡完仍无活三，可以再走布局验证。
                            ok=quick(side,Math.min(7,depth),2500)>=0 ||
                                    (tempo>0 && advance(side,force,row+1,depth,bridges+1,tempo-1,false));
                        } else {
                            ok=quick(side,depth,depth<7 ? 1800 : depth<10 ? 10000 : quiet || !multiStage ? 500000 : 16000)>=0;
                            if (!ok && (!quiet || multiStage) && bridges>0 && tempo>0 && depth>=10)
                                ok=bridge(side,row+1,depth,bridges,tempo-1);
                            if (!ok && multiStage && !quiet && depth>=10) ok=quick(side,depth,300000)>=0;
                        }
                    } finally { tacticalChange(q,-foe); }
                    if (!ok) return false;
                    if (root) verifiedReplies=j+1;
                }
                return true;
            }

            // 只缓存逐一验证成功的进攻局面。多种反冲四顺序常会抵达相同棋盘。
            final HashSet<Long> converted=new HashSet<>();
            boolean advance(int side,int p,int row,int depth,int bridges,int tempo,boolean root) {
                if (top>=LIMIT-2) return false;
                tacticalChange(p,side);
                try {
                    long key=hash^(side==WHITE ? Patterns.whiteTurn : 0);
                    if (converted.contains(key)) return true;
                    if (!follow(side,row,depth,bridges,tempo,root)) return false;
                    if (converted.size()<16384) converted.add(key);
                    return true;
                }
                finally { tacticalChange(p,-side); }
            }

            // 即使对方有活三，布局点本身也可能正好封住它。仍须完整验证应手。
            boolean bridge(int side,int row,int depth,int bridges,int tempo) {
                if (row>=stageMoves.length-2 || top>=LIMIT-4 || (!multiStage && find(3-side,2*FOUR)>=0)) return false;
                int n=plans(side,row,multiStage ? 6 : 4,false);
                for (int i=0;i<n;i++)
                    if (advance(side,stageMoves[row][i],row+1,depth,bridges,tempo,false)) return true;
                return false;
            }

            boolean attempt(int side,int p,int d,int bridges,int tempo,int cap) {
                long saved=branchLimit;
                branchLimit=nodes+cap;
                try { return advance(side,p,1,d,bridges,tempo,true); }
                catch (Timeout ex) {
                    if (ex!=branchStop) throw ex;
                    return false;
                } finally { branchLimit=saved; }
            }

            int tryConversion(int side,int[] quiet,long millis) {
                multiStage=true;
                try { return conversion(side,quiet,millis); }
                finally { multiStage=false; }
            }

            // 先试冲四交换后新增的进攻点，再尝试两次布局。冲四的应手必须唯一，
            // 安静手必须经 follow 对所有空点复核。节点或时间不足只返回未知。
            int conversion(int side,int[] quiet,long millis) {
                if (millis<30) return -1;
                int[] pair=new int[2];
                int[] rush=new int[3],block=new int[3],next=new int[3],rank=new int[3];
                int n=0;
                for (int w=0;w<4;w++) for (long b=forcing[side][w];b!=0;b&=b-1) {
                    int p=64*w+Long.numberOfTrailingZeros(b);
                    int gain=rushLinks(side,p,pair);
                    if (gain<=0) continue;
                    int j=n;
                    while (j>0 && gain>rank[j-1]) {
                        if (j<3) {
                            rush[j]=rush[j-1]; block[j]=block[j-1];
                            next[j]=next[j-1]; rank[j]=rank[j-1];
                        }
                        --j;
                    }
                    if (j<3) {
                        rush[j]=p; block[j]=pair[0]; next[j]=pair[1]; rank[j]=gain;
                        n=Math.min(3,n+1);
                    }
                }
                // 每条路线先拿一次小预算。第二轮才允许单条长变深入。
                for (int pass=0;pass<2;pass++) {
                    if (pass==1 && millis<150) break;
                    for (int i=0;i<n;i++) {
                        checkTime();
                        int cap=pass==0 ? 12000 : i==0 && millis>=1500 ? 4200000 : 400000;
                        tacticalChange(rush[i],side);
                        try {
                            tacticalChange(block[i],3-side);
                            try {
                                ++deepTries;
                                if (attempt(side,next[i],14,2,5,cap)) {
                                    ++deepHits;
                                    return rush[i];
                                }
                            } finally { tacticalChange(block[i],side-3); }
                        } finally { tacticalChange(rush[i],-side); }
                    }
                    for (int i=0;i<Math.min(4,quiet.length);i++) {
                        checkTime();
                        int p=quiet[i];
                        ++deepTries;
                        if (attempt(side,p,14,2,5,pass==0 ? 12000 : 650000)) {
                            ++deepHits;
                            return p;
                        }
                    }
                }
                return -1;
            }

            // 发起冲四的一方可能把关键交叉点送给对方。允许对方在挡住最后一手后
            // 接静手杀。防活三时同样检查直接封堵和所有反冲四，不对防方裁剪。
            int counterPlan(int side,int block,int fork) {
                int[] reply;
                if (block>=0) reply=new int[]{block};
                else {
                    int n=defenses(side,0,fork,-1,false);
                    reply=Arrays.copyOf(order[0],n);
                }
                for (int d:new int[]{2,4,7,10,14,19}) {
                    for (int p:reply) {
                        checkTime();
                        ++forcedTries;
                        int cap=d<=7 ? 20000 : shape[side][p]>=FOUR && block<0 ? 120000 : 4200000;
                        if (attempt(side,p,d,2,7,cap)) { ++forcedHits; return p; }
                    }
                }
                return -1;
            }

            int setupWin(int side,long millis) {
                planTimeout=false;
                if (used<7 || millis<=0 || find(side,FIVE)>=0) return -1;
                int block=find(3-side,FIVE), fork=find(3-side,2*FOUR);
                if (block<0 && find(side,2*FOUR)>=0) return -1;
                long saved=deadline, now=System.nanoTime();
                deadline=now+Math.min(saved-now,millis*1_000_000L);
                try {
                    checkTime();
                    ensureProofTable();
                    if (block>=0 || fork>=0) return counterPlan(side,block,fork);
                    int n=plans(side,0,16,true);
                    int[] quiet=Arrays.copyOf(stageMoves[0],n);
                    // 先扫完整个静手列表，再尝试二次布局。短预算收紧单点限额。
                    int small=millis<150 ? 1200 : millis<500 ? 5000 : 25000;
                    for (int d:new int[]{2,4,7}) for (int p:quiet) {
                        ++shallowTries;
                        verifiedReplies=0;
                        if (attempt(side,p,d,1,5,small)) { ++shallowHits; return p; }
                    }
                    int m=0, dual=-1, merit=0;
                    for (int p=0;p<N;p++) if (shape[side][p]>=THREE) {
                        m=stageInsert(0,m,6,p,tacticalRank(shape[side][p]));
                        if (shape[side][p]<FOUR && shape[3-side][p]>=THREE) {
                            int value=potential[side][p]+Math.min(900,potential[3-side][p]);
                            if (value>merit) { dual=p; merit=value; }
                        }
                    }
                    // 双方都能成活三的交叉点同时涉及攻守，给它独立的迭代验证。
                    int counters=0;
                    for (long bits:forcing[3-side]) counters+=Long.bitCount(bits);
                    if (dual>=0 && millis>=1200 && used>16 && counters<=2) {
                        long outer=deadline, start=System.nanoTime();
                        deadline=start+(outer-start)*9/10;
                        try {
                            for (int d:new int[]{7,10,14,19})
                                if (attempt(side,dual,d,2,7,4000000)) return dual;
                        } catch (Timeout expired) {
                            if (expired!=stop) throw expired;
                        } finally { deadline=outer; }
                        checkTime();
                    }
                    boolean early=top==0 && used<=16;
                    for (int d:new int[]{10,14}) {
                        if ((d==10 && !early) || (d==14 && early)) {
                            int link=tryConversion(side,quiet,(deadline-System.nanoTime())/1000000L);
                            if (link>=0) return link;
                        }
                        for (int i=0;i<m;i++) {
                            int p=stageMoves[0][i];
                            if (shape[side][p]>=FOUR || (i>0 && d==10) || (i==0 && d==14)) continue;
                            if (attempt(side,p,14,1,5,i==0 && used<=16 ? 4000000 : 60000)) return p;
                        }
                        for (int p:quiet) {
                            verifiedReplies=0;
                            if (attempt(side,p,d,1,5,p==quiet[0] ? 1200000 : 490000)) return p;
                        }
                    }
                    for (int d:new int[]{7,10,14,19}) for (int i=0;i<m;i++) {
                        int p=stageMoves[0][i];
                        if (shape[side][p]>=FOUR && attempt(side,p,d,2,7,1200000)) return p;
                    }
                } catch (Timeout incomplete) {
                    planTimeout=true;
                } finally { deadline=saved; }
                return -1;
            }

            boolean losesByForce(int side,int p,int depth,long millis) {
                if (refuted[p]) return true;
                if (millis<=0 || (examined[p]>=depth && depth<MAX_ATTACKS &&
                        (depth<9 || used<6 || stagedDepth[p]>=depth))) return false;
                planTimeout=false;
                boolean direct=find(3-side,2*FOUR)>=0 && shape[side][p]<FOUR;
                change(p,side);
                try {
                    boolean staged=depth>=9 && used>=7;
                    long first=staged ? Math.max(1,millis/(depth==MAX_ATTACKS ? 3 : 2)) : millis;
                    // 直接封三之后尽早检查对手借力转攻，未用完的时间交给布局搜索。
                    if (staged && depth==MAX_ATTACKS)
                        first=Math.min(first,direct || find(side,FIVE)>=0 || find(side,2*FOUR)>=0 ? 450 : 1700);
                    long start=System.nanoTime();
                    int reply=prove(3-side,depth,first,examined[p]==0);
                    if (reply<0 && staged) {
                        long left=millis-(System.nanoTime()-start)/1000000L;
                        reply=setupWin(3-side,left);
                        if (left>0 && !planTimeout) stagedDepth[p]=Math.max(stagedDepth[p],depth);
                    }
                    examined[p]=Math.max(examined[p],finished);
                    if (reply>=0) reject(p,reply);
                    return reply>=0;
                } finally { change(p,-side); }
            }

            void budget(int side,long until) {
                int threats=0;
                for (int p=0;p<N;p++)
                    if (shape[side][p]>=THREE || shape[3-side][p]>=THREE) ++threats;
                boolean opening=used<=6 && find(3-side,2*FOUR)<0;
                boolean danger=find(3-side,2*FOUR)>=0;
                int soft=opening ? 2500 : danger || threats>=10 ? 6000 : threats>=3 ? 3500 : 2000;
                int limit=opening ? 5000 : danger || threats>=10 ? 12500 : threats>=3 ? 8000 : 4500;
                if (mode==EngineMode.MIXED_V12 && used>=7 && used<=16 && (side==WHITE || threats>=4)) {
                    soft=Math.max(soft,5200);
                    limit=Math.max(limit,11000);
                }
                if (longThink) {
                    soft=used<=2 ? 5000 : used<=16 ? 40000 : 27000;
                    limit=used<=2 ? 9000 : used<=16 ? 64000 : 50000;
                }
                if (longThink && mode==EngineMode.MIXED_V12 && used>2) {
                    soft=used<=16 ? 32000 : 26000;
                    limit=used<=16 ? 48000 : 42000;
                }
                long now=System.nanoTime();
                softEnd=now+Math.min(until-now,soft*1_000_000L);
                hardEnd=now+Math.min(until-now,limit*1_000_000L);
                deadline=hardEnd;
            }

            // 每次思考只创建一个隔离的复核引擎，串行提交不同候选。
            // 它不复制主线程的证明表，也不参与主线程的 TT 读写。
            // 进攻线程独占棋盘和证明表，只发布已验证的根着。超时、取消和部分证明均不发布。
            java.util.concurrent.FutureTask<Void> offense;
            volatile long attackNodes;
            int[][] snapshot() {
                int[][] position=new int[SIZE][SIZE];
                for (int i=0;i<SIZE;i++) System.arraycopy(stones,i*SIZE,position[i],0,SIZE);
                return position;
            }
            int attack(int side,long ms,boolean fast,boolean complex) {
                long begin=System.nanoTime();
                int p=prove(side,MAX_ATTACKS,fast ? ms*4/5 : complex ? ms/6 : ms*2/5,true);
                if (p<0) p=setupWin(side,ms-(System.nanoTime()-begin)/1000000L);
                return p;
            }
            void launchAttack(int side,long ms,boolean complex) {
                final int[][] position=snapshot();
                final long end=Math.min(hardEnd,System.nanoTime()+ms*1000000L);
                offense=new java.util.concurrent.FutureTask<>(()->{
                    if (Thread.currentThread().isInterrupted()) return null;
                    Engine worker=new Engine(position,2,mode,longThink,moveNow,true);
                    worker.deadline=end;
                    int p=worker.hard.attack(side,Math.max(0,(end-System.nanoTime())/1000000L),false,complex);
                    attackNodes=worker.nodes;
                    if (STATS && !Thread.currentThread().isInterrupted())
                        System.err.printf("JS9 attack=%d nodes=%d shallow=%d/%d conversion=%d/%d forced=%d/%d%n",
                                p,worker.nodes,worker.hard.shallowHits,worker.hard.shallowTries,worker.hard.deepHits,
                                worker.hard.deepTries,worker.hard.forcedHits,worker.hard.forcedTries);
                    if (p>=0 && !Thread.currentThread().isInterrupted()) attackWin=p;
                    return null;
                });
                launch(offense,"JS9-attack");
            }
            Engine reviewer, backup;
            java.util.concurrent.FutureTask<int[]> pending;
            int pendingMove=-1;
            final boolean[] audited=new boolean[N],submitted=new boolean[N];

            void reject(int p,int reply) {
                if (refuted[p]) return;
                refuted[p]=true; ++refutations;
                refutationMove[p]=reply+1;
                // 先试占住已证实的反击点，不把排序提示当作安全结论。
                if (reply>=0 && reply!=p) rootBonus[reply]=Math.min(1100000,rootBonus[reply]+300000);
                if (STATS && ttKey.length!=0) System.err.printf("JS9 reject=%c%d reply=%c%d%n",
                        65+p/SIZE,p%SIZE+1,65+reply/SIZE,reply%SIZE+1);
            }

            void stopAudit() {
                if (pending!=null) pending.cancel(true);
                pending=null;
                pendingMove=-1;
            }

            void prepareAudit(int side,int p,long reserve) {
                if (pending!=null || submitted[p] || audited[p] || reserve<1_000_000_000L || refuted[p] ||
                        Runtime.getRuntime().availableProcessors()<3 || !PARALLEL) return;
                if (reviewer==null) reviewer=new Engine(snapshot(),2,mode,longThink,moveNow,true);
                final Engine other=reviewer;
                final int prior=examined[p];
                final long spare=hardEnd-System.nanoTime();
                submitted[p]=true;
                pendingMove=p;
                pending=new java.util.concurrent.FutureTask<>(()->{
                    Hard h=other.hard;
                    h.examined[p]=prior;
                    long span=Math.max(reserve,Math.min(spare,longThink ? 34000000000L : 10000000000L));
                    other.deadline=System.nanoTime()+span;
                    long ms=(span/1_000_000L)*19/20;
                    h.losesByForce(side,p,MAX_ATTACKS,ms);
                    return new int[]{h.refutationMove[p],h.examined[p],h.planTimeout ? 1 : 0,
                            (int)h.shallowTries,(int)h.deepTries,(int)h.forcedTries};
                });
                launch(pending,"JS9-review");
            }

            // 主线变化时也收下上一候选已完成的反证。超时或取消不视为安全。
            void collect(boolean wait,long until) {
                if (pending==null || (!wait && !pending.isDone())) return;
                int p=pendingMove;
                try {
                    int[] result;
                    while (true) {
                        long left=until-System.nanoTime();
                        if (!pending.isDone() && (left<=0 || attackWin>=0 || (moveNow!=null && moveNow.get()))) return;
                        try {
                            result=pending.get(Math.max(0,Math.min(20000000L,left)),java.util.concurrent.TimeUnit.NANOSECONDS);
                            break;
                        } catch (java.util.concurrent.TimeoutException expired) {
                            if (!wait) return;
                        }
                    }
                    if (result[0]!=0) reject(p,result[0]-1);
                    examined[p]=Math.max(examined[p],result[1]);
                    // 复核线程只完成了部分搜索时，允许最终复核用剩余时间再试。
                    audited[p]=result[0]!=0 || result[2]==0;
                    if (STATS) System.err.printf("JS9 audit=%c%d reply=%d timeout=%d cumulativeShallow=%d cumulativeConversion=%d cumulativeForced=%d%n",
                            65+p/SIZE,p%SIZE+1,result[0]-1,result[2],result[3],result[4],result[5]);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                } catch (java.util.concurrent.ExecutionException |
                         java.util.concurrent.CancellationException ex) {
                    reviewer=null;
                } finally {
                    if (pending!=null && !pending.isDone()) reviewer=null;
                    stopAudit();
                }
            }

            // 主线连续被反驳后，安静备选可能把对方的关键布局点完全放空。
            // 先给对方排名第一的静手一个有界的证明机会，避免它排在长转换之后。
            // 仅限长考最终复核。候选排名本身不能作为反证。
            boolean checkQuietReply(int side,int p,long slice) {
                long saved=deadline;
                long now=System.nanoTime();
                deadline=now+Math.min(saved-now,Math.min(2400L,slice/3)*1000000L);
                int foe=3-side,reply=-1;
                change(p,side);
                try {
                    checkTime();
                    if (find(side,FIVE)<0 && find(side,2*FOUR)<0 && find(foe,FIVE)<0 &&
                            find(foe,2*FOUR)<0 && plans(foe,0,1,true)>0) {
                        int q=stageMoves[0][0];
                        if (attempt(foe,q,10,1,5,750000)) reply=q;
                    }
                } catch (Timeout expired) {
                    if (expired!=stop) throw expired;
                } finally {
                    change(p,-side);
                    deadline=saved;
                }
                if (reply<0) return false;
                reject(p,reply);
                if (STATS) System.err.printf("JS9 quietReply=%c%d after=%c%d%n",
                        65+reply/SIZE,reply%SIZE+1,65+p/SIZE,p%SIZE+1);
                return true;
            }

            boolean reviewMove(int side,int p,long slice,long until) {
                if (pendingMove==p) collect(true,until);
                if (refuted[p] || audited[p]) return refuted[p];
                long left=(until-System.nanoTime())/1000000L;
                if (left<=0 || attackWin>=0) return false;
                if (longThink && refutations>=2 && refutations<8 && shape[side][p]<THREE && Math.min(left,slice)>=1200) {
                    // 独立分支不继承其它候选的负证明与攻击排序。只分配一次，保留已证胜法。
                    if (backup==null) {
                        backup=new Engine(snapshot(),2,mode,longThink,moveNow,true);
                        backup.hard.ensureProofTable();
                    }
                    backup.deadline=until;
                    if (backup.hard.checkQuietReply(side,p,Math.min(left,slice))) {
                        reject(p,backup.hard.refutationMove[p]-1);
                        return true;
                    }
                    left=(until-System.nanoTime())/1000000L;
                    if (left<=0 || attackWin>=0) return false;
                }
                // 已经正常结束但未完成证明的复核，可以续用该线程的证明表。
                // pending 尚在运行或已取消时绝不复用其可变状态。
                if (submitted[p] && pending==null && reviewer!=null) {
                    Hard h=reviewer.hard;
                    reviewer.deadline=until;
                    boolean bad=h.losesByForce(side,p,MAX_ATTACKS,Math.min(left,slice));
                    if (bad) reject(p,h.refutationMove[p]-1);
                    examined[p]=Math.max(examined[p],h.examined[p]);
                    return bad;
                }
                return losesByForce(side,p,MAX_ATTACKS,Math.min(left,slice));
            }

            // 最终复核专用。即使迭代加深在新的一层耗尽时间，也不挤占这段预算。
            // 优先回到上一条通过主搜索的变化，再用根节点备选。未知不等于赢或输。
            int review(int side,int best,int[] candidates,long until) {
                deadline=until;
                int[] choices=new int[N];
                boolean[] seen=new boolean[N];
                int n=0;
                choices[n++]=best;
                seen[best]=true;
                for (int i=previousCount-1;i>=0;i--) {
                    int p=previous[i];
                    if (!seen[p]) { choices[n++]=p; seen[p]=true; }
                }
                for (int p:candidates) if (!seen[p]) {
                    choices[n++]=p;
                    seen[p]=true;
                }
                int fallback=best;
                // 仅在主线接连被证伪时，允许用尚未动用的主搜索时间复核替代着。
                // 不突破原主时限加复核预留，整轮最多增加四秒。
                boolean extendedReview=false;
                long extraEnd=Math.min(turnEnd,until+Math.max(0,Math.min(4000000000L,hardEnd-System.nanoTime())));
                for (int i=0;i<n;i++) {
                    int p=choices[i];
                    if (!refuted[p]) {
                        if (!extendedReview && longThink && refutations>=2 && refutations<8) {
                            extendedReview=true;
                            until=deadline=extraEnd;
                        }
                        long remaining=(until-System.nanoTime())/1_000_000L;
                        if (remaining<=0 || Thread.currentThread().isInterrupted() || (moveNow!=null && moveNow.get())) return p;
                        long slice=Math.min(longThink ? 7500 : 4200,remaining*9/10);
                        if (!reviewMove(side,p,slice,until)) {
                            collect(false,0);
                            // 超时且深层突然改选时，保留此前经过更深入战术检查的稳定候选。
                            if (i==0 && examined[p]<MAX_ATTACKS && previousCount>=3
                                    && previous[previousCount-1]==p) {
                                int old=previous[previousCount-2];
                                if (old!=p && old==previous[previousCount-3] && !refuted[old] && !audited[p]
                                        && examined[old]>examined[p]) return old;
                            }
                            return p;
                        }
                    }
                    if (examined[p]>examined[fallback]) fallback=p;
                }
                // 原候选全败时，普通局面再检查此前被限宽挤掉的点。
                // 面临活三时 defenses 已经完整枚举合法防法，无须补点。
                if (find(3-side,2*FOUR)<0 && find(3-side,FIVE)<0 && until-System.nanoTime()>150000000L) {
                    int count=0;
                    for (int p=0;p<N;p++) if (stones[p]==0 && neighbors[p]!=0 && !seen[p] && !refuted[p]) {
                        int rank=rankMove(side,0,p,-1,shape[side][p],shape[3-side][p],true);
                        count=insert(0,count,12,p,rank);
                    }
                    int[] extra=Arrays.copyOf(order[0],count);
                    for (int p:extra) {
                        if (Thread.currentThread().isInterrupted() || attackWin>=0 || (moveNow!=null && moveNow.get())) break;
                        long left=(until-System.nanoTime())/1000000L;
                        if (left<100) break;
                        ++salvage;
                        if (!losesByForce(side,p,MAX_ATTACKS,Math.min(left-10,longThink ? 900 : 500))) return p;
                    }
                }
                return fallback;
            }

            long nextCost;
            int forecastStop, retries, salvage;
            int searching=-1, abandoned;
            int singleDefense(int side,int[] candidates) {
                if (find(3-side,2*FOUR)<0) return -1;
                int direct=-1;
                for (int q:candidates) if (!refuted[q] && shape[side][q]<FOUR) {
                    if (direct>=0) return -1;
                    direct=q;
                }
                return direct;
            }
            final Timeout disproved=new Timeout();
            // 检查是否值得开启下一层。用跨两层的增长率平滑奇偶震荡，避免仅靠固定倍数。
            boolean enough(int d,int stable,long cost,long last,long older,long now) {
                long left=hardEnd-now;
                if (left<=0) return true;
                if (d<4 || last<=0) return false;
                double r=(double)cost/Math.max(1,last);
                double growth=older>0 ? Math.sqrt((double)cost/older) : r;
                double factor=Math.max(2.25,Math.min(5.5,0.65*growth+0.35*r));
                long base=Math.max(cost,(long)(last*1.3));
                nextCost=(long)(base*factor);
                // 稳定主线提早收束；若刚换着，允许继续用于确认新首选。
                boolean settled=stable>=2 && d>=6;
                if (settled && now>=softEnd) { forecastStop=1; return true; }
                if (cost<30000000L || d<5) return false;
                long room=settled ? Math.min(left,Math.max(0,softEnd-now)+
                        (longThink ? 6500000000L : 1500000000L)) : left;
                if (settled && now<softEnd && softEnd-now>(longThink ? 14000000000L : 3000000000L))
                    room=left;
                if (nextCost>(settled ? room : room*5/4)) { forecastStop=2; return true; }
                return false;
            }

            Point chooseHard(int side,long until,java.util.function.Consumer<List<Point>> report) {
                boolean mixed=mode==EngineMode.MIXED_V12;
                turnEnd=until;
                budget(side,until);
                rootCount=generate(side,0,1,-1,false);
                int best=rootCount>0 ? order[0][0] : find(3-side,2*FOUR);
                if (best<0) for (int p=0;p<N;p++) if (stones[p]==0) { best=p; break; }
                if (rootCount<2 || (used==1 && !longThink)) return point(best);
                int[] candidates=Arrays.copyOf(order[0],rootCount);
                int stable=0;
                long lastLayer=0, olderLayer=0;
                long now=System.nanoTime();
                boolean audit=mixed && used>4;
                long available=Math.max(0,(until-now)/1000000L);
                boolean fast=available<2000;
                long reserve=audit ? Math.max(0,Math.min(longThink ? 8_000_000_000L : 4_500_000_000L,(until-now)/(fast ? 5 : 3))) : 0;
                long mainLimit=until-reserve;
                if (hardEnd-mainLimit>0) deadline=hardEnd=mainLimit;
                try {
                    checkTime();
                    if (mixed) {
                        // 活三密集的开局多给一次布局转换机会，复核时间仍单独保留。
                        long attackMs=Math.min(longThink ? 8500 : 3400,(hardEnd-System.nanoTime())/2_500_000L);
                        int live=0;
                        for (int p=0;p<N;p++) if (shape[side][p]>=THREE && shape[side][p]<FOUR) ++live;
                        boolean complex=used>=7 && used<=16 && live>=4 && find(3-side,2*FOUR)<0;
                        if (complex) attackMs=Math.min(longThink ? 10000 : 6800,
                                (hardEnd-System.nanoTime())*3/5000000L);
                        if (fast) attackMs=available/7;
                        ensureProofTable();
                        checkTime();
                        boolean parallelAttack=!fast && PARALLEL && used>=5 && attackMs>=700 &&
                                Runtime.getRuntime().availableProcessors()>=3;
                        if (parallelAttack) {
                            // 保留短杀的同步快路。后台可用主搜索的时间继续证明更深的攻势。
                            int kill=prove(side,4,Math.min(40,attackMs/20),true);
                            if (kill>=0) { lastProof=kill; return point(kill); }
                            launchAttack(side,Math.min(attackMs*3/2,longThink ? 15000 : 8000),complex);
                            if (used>=7) plans(side,0,16,true);
                        } else {
                            int kill=attack(side,attackMs,fast,complex);
                            if (kill>=0) { lastProof=kill; return point(kill); }
                        }
                        checkTime();
                        // 假设对手先行只用于排序，反杀判定必须在实际落子之后做。
                        opponentPlan=prove(3-side,7,Math.min(150,available/35),false);
                    }
                    for (int p=0;p<N;p++) if (stones[p]==0 && neighbors[p]!=0) {
                        checkTime();
                        rootBonus[p]=afterMove(side,p);
                    }
                    if (mixed && find(3-side,2*FOUR)>=0) compareBlocks(side,candidates);
                    int currentCount=generate(side,0,1,-1,false);
                    if (currentCount==0) return point(best);
                    rootCount=currentCount+refutations;
                    candidates=Arrays.copyOf(order[0],currentCount);
                    best=candidates[0];
                    int max=mode==EngineMode.V3_COMPAT ? (longThink ? 11 : 9) : longThink ? 17 : 13;
                    if (audit && watch>=0 && reserve>=1000000000L)
                        prepareAudit(side,watch,Math.min(mainLimit-System.nanoTime(),reserve+1500000000L));
                    for (int d=1;d<=max;d++) {
                        collect(false,0);
                        if (completedDepth>=6 && refuted[best]) {
                            int direct=singleDefense(side,candidates);
                            if (direct>=0) { best=direct; forecastStop=3; break; }
                        }
                        // 前一层的最优手可能成为最终选择。只有下一层确实开始时才并行复核。
                        if (audit && completedDepth>=6 && !refuted[best])
                            prepareAudit(side,best,reserve);
                        long layerStart=layerStarted=System.nanoTime();
                        int score;
                        try {
                            score=search(side,0,d,-INF,INF);
                        } catch (Timeout interrupted) {
                            if (interrupted!=disproved) throw interrupted;
                            // 这一层没有完整分数，不更新已完成深度。若尚有多种防法，
                            // 用剩余时间快速重排候选，之后仍按正常流程逐一复核。
                            layerStarted=0;
                            int direct=singleDefense(side,candidates);
                            if (direct>=0) best=direct;
                            else {
                                long budget=hardEnd-System.nanoTime();
                                if (budget>100000000L) {
                                    deadline=System.nanoTime()+Math.min(budget/2,longThink ? 2500000000L : 700000000L);
                                    try {
                                        search(side,0,Math.min(6,d-2),-INF,INF);
                                        if (length[0]>0 && !refuted[pv[0][0]]) best=pv[0][0];
                                    } catch (Timeout expired) {
                                        if (expired!=stop) throw expired;
                                    } finally { deadline=hardEnd; }
                                }
                            }
                            forecastStop=4;
                            break;
                        }
                        checkTime();
                        if (length[0]==0) break;
                        layerStarted=0;
                        int p=pv[0][0];
                        if (audit && d>=3 && refutations<rootCount-1) {
                            int depth=d<6 ? 6 : d<9 ? 9 : longThink ? 15 : 12;
                            long ms=d<6 ? 90 : d<9 ? 240 : longThink ? 1000 : 450;
                            if (fast) ms=Math.min(ms,available/40);
                            // 正在并行复核同一着时，主线程继续加深，避免重复耗时。
                            collect(false,0);
                            if (refuted[p] || (pendingMove!=p && !audited[p] && losesByForce(side,p,depth,ms))) {
                                if (refuted[best]) {
                                    for (int q:candidates) if (!refuted[q]) { best=q; break; }
                                }
                                ++retries;
                                long elapsed=System.nanoTime()-layerStart;
                                if (d>=7 && elapsed>300000000L && (3*elapsed>=hardEnd-System.nanoTime() ||
                                        (elapsed>2000000000L && find(3-side,2*FOUR)>=0))) {
                                    // 若只剩一个直接防点，先查这手。保留其它反冲四作为复核备选。
                                    int direct=singleDefense(side,candidates);
                                    if (direct>=0) best=direct;
                                    forecastStop=3;
                                    break;
                                }
                                // 重搜同一层本身也会耗尽时限。连续失败时转入独立的应手检查。
                                if (retries>=5 && (refutations>=8 || System.nanoTime()>=softEnd)) break;
                                --d;
                                continue;
                            }
                        }
                        stable=p==best ? stable+1 : 0;
                        best=p;
                        previous[previousCount++]=p;
                        completedDepth=d;
                        if (report!=null) {
                            List<Point> line=new ArrayList<>();
                            for (int i=0;i<Math.min(6,length[0]);i++) line.add(point(pv[0][i]));
                            report.accept(line);
                        }
                        if (Math.abs(score)>MATE-LIMIT) break;
                        now=System.nanoTime();
                        long cost=now-layerStart;
                        if (mixed && !fast && enough(d,stable,cost,lastLayer,olderLayer,now)) break;
                        olderLayer=lastLayer;
                        lastLayer=cost;
                        if (now-softEnd>=0 && stable>=1 && (!mixed || stable>=3 || d>=10)) break;
                        if (stable>=2 && d>=5 && hardEnd-now<2*(now-layerStart)) break;
                        if (!mixed && d>=5 && stable==0 && used>4 && hardEnd-now<1500000000L) {
                            deadline=hardEnd=now+Math.min(mainLimit-now,hardEnd-now+2000000000L);
                        }
                    }
                } catch (Timeout incomplete) {
                    if (layerStarted!=0) unfinishedNanos=System.nanoTime()-layerStarted;
                }
                // “立即出手”也要避开已经查明的败着。review 在收到中断时只选已有备选。
                if (attackWin>=0) return point(attackWin);
                if (audit) {
                    now=System.nanoTime();
                    collect(false,0);
                    if (refuted[best]) {
                        int direct=singleDefense(side,candidates);
                        if (direct>=0) best=direct;
                    }
                    int shown=previousCount==0 ? -1 : previous[previousCount-1];
                    int chosen=review(side,best,candidates,now+Math.min(until-now,reserve));
                    if (chosen!=shown && report!=null) report.accept(Collections.singletonList(point(chosen)));
                    best=chosen;
                }
                return point(best);
            }
        }

        private int staticScore(int side) {
            if (hard!=null) return hard.evaluate(side);
            return total[side]-total[3-side];
        }

        private int single(int ply,int p,int score) {
            pv[ply][0]=p; length[ply]=1;
            return score;
        }

        // depth <= 0 时延伸强制应手；安静位置保留静态分数，不被迫下坏冲四。
        private int search(int side,int ply,int depth,int alpha,int beta) {
            int credits=hard!=null && mode==EngineMode.MIXED_V12 ? (longThink ? 3 : 2) : 0;
            return search(side,ply,depth,alpha,beta,credits);
        }

        // 仅在必须防成五时消耗延伸额度。限额随路径传递，重搜和零窗口必须一致。
        private int search(int side,int ply,int depth,int alpha,int beta,int credits) {
            ++nodes;
            checkTime();
            // 只有主线程收取复核结果；副线程不写主棋盘。仅中止已被证明失败的根分支。
            if ((nodes&255)==0 && ply>0 && hard!=null && hard.pendingMove==hard.searching &&
                    hard.searching>=0 && hard.pending!=null && hard.pending.isDone()) {
                hard.collect(false,0);
                if (hard.refuted[hard.searching]) throw hard.disproved;
            }
            length[ply]=0;
            if (used==N) return 0;
            int foe=3-side, win=find(side,FIVE);
            if (win>=0) return single(ply,win,MATE-ply-1);
            int block=find(foe,FIVE);
            if (block>=0) {
                long[] bits=winning[foe];
                int w=block>>>6;
                if ((bits[w] & (bits[w]-1))!=0) return single(ply,block,-MATE+ply+2);
                for (int j=w+1;j<4;j++) if (bits[j]!=0) return single(ply,block,-MATE+ply+2);
            } else {
                int fork=find(side,2*FOUR);
                if (fork>=0) return single(ply,fork,MATE-ply-3);
            }
            int extension=hard!=null ? 10 : mode==EngineMode.V3_COMPAT ? 3 : 6;
            if (depth<=-extension || ply>=LIMIT-2) return staticScore(side);
            long key=hash^(side==WHITE ? Patterns.whiteTurn : 0);
            int slot=(int)(key^(key>>>32))&mask;
            int hint=-1, original=alpha;
            int qs=-1;
            if (depth<=0 && qKey.length!=0) {
                qs=slot&(qKey.length-1);
                long data=qData[qs];
                if (qKey[qs]==key && (int)(data>>>48)==1-depth) {
                    int v=(int)data, flag=(int)(data>>>32)&3;
                    if (flag==EXACT || (flag==LOWER && v>=beta) || (flag==UPPER && v<=alpha)) {
                        ++qCuts;
                        int move=((int)(data>>>34)&255)-1;
                        return move<0 ? v : single(ply,move,v);
                    }
                }
            }
            if (ttFlag[slot]!=0 && ttKey[slot]==key) {
                ++ttHits;
                hint=ttMove[slot];
                // 低两位存界限，高位存剩余额度。额度不同只能借用排序提示。
                if (depth>0 && ttDepth[slot]>=depth && ply>0 && (ttFlag[slot]>>>2)==credits) {
                    int v=ttValue[slot], flag=ttFlag[slot]&3;
                    if (flag==EXACT || (flag==LOWER && v>=beta) || (flag==UPPER && v<=alpha))
                        return single(ply,hint,v);
                }
            }
            if (share && hint<0 && depth>=2 && ply>0) {
                hint=Hints.get(key);
                if (hint>=0 && stones[hint]==EMPTY) ++hintHits;
                else hint=-1;
            }
            boolean quiet=depth<=0 && block<0 && find(foe,2*FOUR)<0;
            int best=quiet ? staticScore(side) : -INF, bestMove=-1;
            if (quiet) {
                if (best>=beta) return best;
                alpha=Math.max(alpha,best);
            }
            int n=generate(side,ply,depth,hint,depth<=0);
            if (n==0) {
                if (quiet) return best;
                int danger=find(foe,2*FOUR);
                if (danger>=0) return single(ply,danger,-MATE+ply+4);
                return staticScore(side);
            }
            int extend=0;
            if (credits>0 && block>=0 && n==1 && depth>0) {
                // 长考保留首次延伸；连续交换或计时模式优先延伸反击和复合威胁。
                // 判断只依赖当前局面、深度和余额，因此零窗口重搜与置换表语义一致。
                boolean counter=shape[side][block]>=THREE || find(foe,2*FOUR)>=0;
                if (counter || (longThink && credits==3) || (depth<=2 && hard.junction(side,block))) extend=1;
            }
            int childDepth=depth-1+extend, remaining=credits-extend;
            if (extend!=0) ++hard.extensions;
            boolean reduce=hard!=null && mode==EngineMode.MIXED_V12 && depth>=3
                    && ply>0 && block<0 && find(foe,2*FOUR)<0;
            for (int i=0;i<n;i++) {
                int p=order[ply][i], score;
                if (ply==0 && hard!=null) hard.searching=p;
                // 只对排序靠后的安静着法缩减，威胁、强防、主线与杀手不减。
                int reduction=0;
                if (reduce && i>=4 && p!=hint && p!=killer[ply] &&
                        shape[side][p]<THREE && shape[foe][p]<THREE &&
                        (ply>2 || (!hard.junction(side,p) && !hard.junction(foe,p)))) {
                    reduction=depth>=6 && i>=8 && beta==alpha+1 ? 2 : 1;
                }
                change(p,side);
                try {
                    if (i==0 || best==-INF || mode==EngineMode.V3_COMPAT) {
                        score=-search(foe,ply+1,childDepth,-beta,-alpha,remaining);
                    } else {
                        score=-search(foe,ply+1,childDepth-reduction,-alpha-1,-alpha,remaining);
                        if (reduction>0 && score>alpha)
                            score=-search(foe,ply+1,childDepth,-alpha-1,-alpha,remaining);
                        if (score>alpha && score<beta)
                            score=-search(foe,ply+1,childDepth,-beta,-alpha,remaining);
                    }
                } catch (Timeout end) {
                    if (ply!=0 || hard==null || end!=hard.disproved) throw end;
                    ++hard.abandoned;
                    if (i==0 && depth>=7 && (depth>=12 || find(foe,2*FOUR)>=0)) throw end;
                    continue;
                } finally {
                    change(p,-side);
                    if (ply==0 && hard!=null) hard.searching=-1;
                }
                if (score>best) {
                    best=score; bestMove=p;
                    pv[ply][0]=p;
                    length[ply]=1+length[ply+1];
                    System.arraycopy(pv[ply+1],0,pv[ply],1,length[ply+1]);
                }
                if (score>alpha) alpha=score;
                if (alpha>=beta) {
                    if (depth>0) {
                        killer[ply]=p;
                        history[side][p]+=depth*depth;
                    }
                    break;
                }
            }
            if (ply==0 && best==-INF) return 0;
            if (qs>=0) {
                // 未完成的层从异常退出，不能写入。静态叶子可没有最佳着法。
                int flag=best<=original ? UPPER : best>=beta ? LOWER : EXACT;
                qKey[qs]=key;
                qData[qs]=((long)(1-depth)<<48)|((long)(bestMove+1)<<34)|((long)flag<<32)|(best&0xffffffffL);
            }
            // 同一搜索内棋子数唯一确定 ply，故 mate 分无需跨根换算。
            if (depth>0 && (ttFlag[slot]==0 || depth>=ttDepth[slot])) {
                if (share && depth>=3 && ply>0 && bestMove>=0 && best>original) Hints.put(key,depth,bestMove);
                ttKey[slot]=key; ttDepth[slot]=(byte)depth;
                ttValue[slot]=best; ttMove[slot]=bestMove;
                ttFlag[slot]=(byte)((credits<<2)|(best<=original ? UPPER : best>=beta ? LOWER : EXACT));
            }
            return best;
        }

        private static Point point(int p) { return p<0 ? null : new Point(p/SIZE,p%SIZE); }

        Point choose(int side,long until,java.util.function.Consumer<List<Point>> report) {
            deadline=until;
            nodes=completedDepth=0;
            if (used==N) return null;
            if (used==0) return point(CENTER);
            int p=find(side,FIVE);
            if (p>=0) return point(p);
            p=find(3-side,FIVE);
            if (p>=0) return point(p);
            p=find(side,2*FOUR);
            if (p>=0) return point(p);
            if (hard!=null) {
                long started=System.nanoTime();
                try {
                    Point result=hard.chooseHard(side,until,report);
                    int win=attackWin;
                    if (win>=0) {
                        hard.lastProof=win;
                        if (report!=null) report.accept(Collections.singletonList(point(win)));
                        return point(win);
                    }
                    return result;
                }
                finally {
                    if (hard.offense!=null) hard.offense.cancel(true);
                    hard.stopAudit();
                    if (STATS) System.err.printf("JS9 qCuts=%d attackNodes=%d forecastMs=%d stop=%d retries=%d extra=%d abandoned=%d%n",
                            qCuts,hard.attackNodes,hard.nextCost/1000000L,hard.forecastStop,hard.retries,hard.salvage,hard.abandoned);
                    if (STATS) System.err.printf("JS9 ply=%d side=%d depth=%d nodes=%d ttHits=%d shared=%d refuted=%d proven=%d incompleteMs=%d planTimeout=%b extensions=%d shallow=%d/%d conversion=%d/%d forced=%d/%d ms=%d%n",
                            used,side,completedDepth,nodes,ttHits,hintHits,hard.refutations,hard.lastProof,hard.unfinishedNanos/1000000L,hard.planTimeout,
                            hard.extensions,hard.shallowHits,hard.shallowTries,hard.deepHits,hard.deepTries,
                            hard.forcedHits,hard.forcedTries,(System.nanoTime()-started)/1000000L);
                }
            }
            int n=generate(side,0,1,-1,false);
            int best=n>0 ? order[0][0] : find(3-side,2*FOUR);
            if (best<0) for (int q=0;q<N;q++) if (stones[q]==0) { best=q; break; }
            if (n<2 || used==1) return point(best);
            try {
                if (mode==EngineMode.MIXED_V12) {
                    vcfLeft=500+level*1250;
                    int forced=vcf(side,0,3+level*2);
                    if (forced>=0) return point(forced);
                }
                int max=mode==EngineMode.V3_COMPAT ? 2+level : 3+level*2;
                for (int d=1; d<=max; d++) {
                    int v=search(side,0,d,-INF,INF);
                    checkTime();
                    if (length[0]>0) {
                        best=pv[0][0];
                        completedDepth=d;
                        if (report!=null) {
                            List<Point> line=new ArrayList<>();
                            for (int i=0;i<Math.min(6,length[0]);i++) line.add(point(pv[0][i]));
                            report.accept(line);
                        }
                    }
                    if (Math.abs(v)>MATE-LIMIT) break;
                }
            } catch (Timeout ignored) {
                // 递归 finally 已完成回滚。只返回上一完整层，或战术筛选后的首选。
            }
            return point(best);
        }
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new GomokuGUIadvanced_v12JS9().setVisible(true));
    }
}
