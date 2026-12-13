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
 * 五子棋 v12JS5e — 自由规则，五连或长连获胜。坐标沿用 board[x][y]。
 * Swing 只维护正式棋盘；搜索在独立局面上执行，按版本号交回结果。
 * 困难模式额外评估多线布局和先手，混合困难单独预留时间验证双方的连续威胁。简单和中等沿用 JS4。
 * JS5e：困难搜索按层回滚、紧凑查表、并行预思考。原版时限、层数与着法评分不变。
 * JS5：困难模式的安静着法试探、冲四后续与反击评估、增量威胁表、长考及随时落子。
 * 混合模式：连续冲四 + PVS；仅JS：窗口评分 + PVS；v3：传统 alpha-beta。
 */
public class GomokuGUIadvanced_v12JS5e extends JFrame {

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
    private boolean humanAsBlack = true;         // PVE：玩家是否先手（玩家固定执黑）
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

    public GomokuGUIadvanced_v12JS5e() {
        super("Gomoku — 五子棋 v12JS5e");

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

    private void toggleFirst() {
        humanAsBlack = !humanAsBlack;
        reset();
        if (humanAsBlack) status.setText("玩家先手(黑)");
    }

    private void reset() {
        abortAIAndCleanup();
        playerTimer.stop();
        for (int[] row : board) Arrays.fill(row, EMPTY);
        moves.clear();
        demoPaused = gameOver = false;
        firstColor = gameMode == GameMode.PVE && !demoMode && !humanAsBlack ? WHITE : BLACK;
        currentColor = firstColor;
        history.startStopwatch();
        demoBtn.setText(demoMode ? "暂停演示" : "演示模式");
        aiTimerLabel.setText(gameMode == GameMode.PVE ? "AI: 待机" : "AI：已禁用");
        resumeTurn();
    }

    private void resumeTurn() {
        playerTimer.stop();
        boardPanel.repaint();
        playerTurn = !demoMode && !demoPaused && currentColor == BLACK;
        if (gameMode == GameMode.PVP) {
            updatePlayerTimerLabelForDifficulty();
            status.setText(currentColor == BLACK ? "轮到：黑方" : "轮到：白方");
        } else if (demoMode) {
            updatePlayerTimerLabelForDifficulty();
            status.setText(currentColor == BLACK ? "演示：黑方思考" : "演示：白方思考");
            aiMove();
        } else if (playerTurn) {
            status.setText("落子：玩家(黑)");
            startPlayerTimer();
            refreshPredictions();
        } else {
            status.setText("AI 思考中...");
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
        if (gameMode == GameMode.PVP || (!demoMode && color == BLACK))
            betaPV = Collections.emptyList();
        boardPanel.repaint();
        boolean won = winAt(board, p.x, p.y, color);
        if (won || moves.size() == SIZE*SIZE) {
            clearPredictions();
            gameOver = true;
            String name = color == BLACK ? "黑方" : "白方";
            if (demoMode) name += "(AI)";
            else if (gameMode == GameMode.PVP) name += "(玩家)";
            else name = color == BLACK ? "玩家(黑)" : "AI(白)";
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
            if (board[last.x][last.y] == WHITE) n = 2;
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
            // 旧版坐标存档默认为黑先；白先额外记录首手颜色。
            if (firstColor == WHITE) pw.println("WHITE");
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
        try (Scanner sc = new Scanner(new File("gomoku_save.txt"))) {
            if (sc.hasNext("WHITE")) { sc.next(); first = WHITE; }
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
        if (gameMode == GameMode.PVE) humanAsBlack = first == BLACK;
        currentColor = next;
        for (int i=0; i<SIZE; ++i) System.arraycopy(snap[i],0,board[i],0,SIZE);
        moves.clear();
        moves.addAll(path);
        history.startStopwatch();
        gameOver = winner != EMPTY || moves.size() == SIZE*SIZE;
        aiTimerLabel.setText(gameMode == GameMode.PVE ? "AI: 待机" : "AI：已禁用");
        boardPanel.repaint();
        if (!gameOver) resumeTurn();
        else status.setText(winner == EMPTY ? "和棋" : winner == BLACK ? "黑方胜利" : "白方胜利");
    }

    // 玩家思考期间预演几个独立的下一回合。只接受 225 格完全一致、
    // 轮到白方、同模式同预算的任务，未命中时走原始冷启动路径。
    static final class Prediction {
        final int[][] position;
        final boolean extended;
        final AtomicBoolean request=new AtomicBoolean();
        volatile List<Point> line=Collections.emptyList();
        final java.util.concurrent.FutureTask<Point> task;
        Prediction(int[][] board,int p,boolean extended) {
            this.extended=extended;
            position=new int[SIZE][];
            for (int i=0;i<SIZE;i++) position[i]=board[i].clone();
            position[p/SIZE][p%SIZE]=BLACK;
            task=new java.util.concurrent.FutureTask<>(()->{
                if (Thread.currentThread().isInterrupted()) return null;
                Engine e=new Engine(position,2,EngineMode.MIXED_V12,extended,request);
                long end=System.nanoTime()+(extended ? LONG_AI_SEC : AI_TIME_SEC)*1_000_000_000L;
                return e.choose(WHITE,end,pv->line=pv);
            });
            launch(task,"JS5e-ponder-"+p);
        }
        void cancel() { request.set(true); task.cancel(true); }
        boolean matches(int[][] b,int side,int level,EngineMode mode,boolean longGame) {
            return side==WHITE && level==2 && mode==EngineMode.MIXED_V12 &&
                    longGame==extended && !task.isCancelled() && Arrays.deepEquals(position,b);
        }
    }

    static List<Prediction> predict(int[][] b,int preferred,boolean extended,int count,List<Prediction> old) {
        List<Prediction> jobs=new ArrayList<>();
        Engine e=new Engine(b,2,EngineMode.MIXED_V12,extended,null);
        if (e.find(BLACK,Engine.FIVE)>=0) {
            for (Prediction job:old) job.cancel();
            return jobs;
        }
        int forced=e.find(WHITE,Engine.FIVE);
        if (forced>=0) preferred=forced;
        else for (int p=0;p<Engine.N;p++) if (e.stones[p]==0 && e.neighbors[p]!=0)
            e.hard.rootBonus[p]=e.hard.afterMove(BLACK,p);
        int n=e.generate(BLACK,0,1,preferred,false);
        for (int i=-1;i<n && jobs.size()<count;i++) {
            int p=i<0 ? preferred : e.order[0][i];
            if (p<0 || p>=Engine.N || e.stones[p]!=0 || (i>=0 && p==preferred)) continue;
            Prediction reuse=null;
            b[p/SIZE][p%SIZE]=BLACK;
            for (Prediction job:old) if (job.matches(b,WHITE,2,EngineMode.MIXED_V12,extended)) {
                reuse=job;
                break;
            }
            b[p/SIZE][p%SIZE]=EMPTY;
            jobs.add(reuse!=null ? reuse : new Prediction(b,p,extended));
        }
        for (Prediction job:old) if (!jobs.contains(job)) job.cancel();
        return jobs;
    }

    // EDT 定时器只在主线首着变化时更新预演。预演引擎自身不会递归创建下一轮预演。
    private int predictedWhite=-1;
    private void anticipate() {
        if (!PARALLEL || !ponderBox.isSelected() || !activeHard || timed || demoMode ||
                gameMode!=GameMode.PVE || engineMode!=EngineMode.MIXED_V12 || difficulty!=2 ||
                currentColor!=WHITE || moveRequest==null || moveRequest.get() || betaPV.isEmpty() ||
                System.nanoTime()-thoughtStart<2_000_000_000L) return;
        int count=Math.min(4,Runtime.getRuntime().availableProcessors()/4);
        if (count<2) return;
        Point first=betaPV.get(0);
        int key=first.x*SIZE+first.y;
        if (key==predictedWhite || pInvalid(first)) return;
        predictedWhite=key;
        int[][] b=copyBoard();
        b[first.x][first.y]=WHITE;
        if (winAt(b,first.x,first.y,WHITE)) { clearPredictions(); return; }
        int preferred=betaPV.size()>1 ? betaPV.get(1).x*SIZE+betaPV.get(1).y : -1;
        predictions=predict(b,preferred,true,count,predictions);
    }

    private final JCheckBox ponderBox=new JCheckBox("后台预思考",PARALLEL);
    private List<Prediction> predictions=Collections.emptyList();
    private Prediction activePrediction;

    private void clearPredictions() {
        predictedWhite=-1;
        for (Prediction job:predictions) job.cancel();
        predictions=Collections.emptyList();
    }

    private void refreshPredictions() {
        predictedWhite=-1;
        if (gameMode==GameMode.PVE && playerTurn && !gameOver && !demoMode && !demoPaused && !aiThinking)
            status.setText("落子：玩家(黑)");
        if (!PARALLEL || !ponderBox.isSelected() || gameMode!=GameMode.PVE ||
                gameOver || demoMode || demoPaused || !playerTurn || aiThinking ||
                difficulty!=2 || engineMode!=EngineMode.MIXED_V12 || moves.size()<2) {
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
        predictions=predict(copyBoard(),preferred,!timed,count,predictions);
        if (!predictions.isEmpty()) status.setText("玩家(黑) · 预思考"+predictions.size()+"路");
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
            status.setText("时间结束，玩家判负");
            history.finishAndStore(copyBoard(), "AI(白)", difficulty);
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
        static final int MASK=(1<<16)-1;
        // 主搜索最多 17 层加 10 层延伸；战术搜索独立使用同一组工作区。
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
        final long[] ttKey=new long[MASK+1];
        final int[] ttValue=new int[MASK+1], ttMove=new int[MASK+1];
        final byte[] ttDepth=new byte[MASK+1], ttFlag=new byte[MASK+1];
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
            longThink=extended && level==2;
            moveNow=request;
            this.level=level;
            this.mode=mode;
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
                    || System.nanoTime()-deadline>=0) throw stop;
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
            final int[] rootBonus=new int[N];
            final boolean[] refuted=new boolean[N];
            final int[] examined=new int[N], previous=new int[LIMIT];
            int finished, previousCount;
            // VCT 每次进攻最多占两行 order，2 * MAX_ATTACKS 必须小于 LIMIT。
            static final int MAX_ATTACKS=21, PROOF_MASK=(1<<19)-1;
            // 分离于 PVS 的局面表。正数为已证明的进攻点 + 1，负数为已完整查过的层数。
            // 负数只可跳过同一搜索范围，绝不能证明该局面安全。
            long[] proofKey;
            short[] proofResult;
            int refutations, rootCount, opponentPlan=-1;
            long softEnd, hardEnd;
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

            int rankMove(int side,int ply,int p,int hint,int a,int b,boolean root) {
                int own=potential[side][p], other=potential[3-side][p];
                int rank=own*110+other*99+Math.min(own,other)*56
                        + Math.min(22000,history[side][p]*4)
                        + 14-Math.abs(p/SIZE-7)-Math.abs(p%SIZE-7);
                if (a>=FOUR) rank+=48000;
                if (b>=2*THREE && b<FOUR) rank+=60000;
                if (p==hint) rank+=100000000;
                else if (p==killer[ply]) rank+=20000;
                if (root) rank+=rootBonus[p]+(p==opponentPlan ? 400000 : 0);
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
                    if (a>=THREE && two+sleep>0) kind|=COMBO;
                    flags[p]=kind;
                    ranks[p]=rank;
                    pool[size++]=p;
                }
                cap=Math.min(N,Math.max(cap,protectedCount+(root ? 16 : early ? 8 : 6)));
                // 先保留综合最高分和上一轮主线，再分配互不重复的专项名额。
                count=reserve(ply,count,size,-1,root ? 6 : 2,cap);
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
                        n=insert(ply,n,N,p,score);
                    }
                }
                for (int i=0;i<n;i++) {
                    int p=order[ply][i];
                    tacticalChange(p,side);
                    boolean won;
                    try {
                        won=allRepliesLose(side,ply+1,left-1);
                    } finally { tacticalChange(p,-side); }
                    if (won) {
                        proofKey[slot]=key;
                        proofResult[slot]=(short)(p+1);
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

            // 尝试在连续威胁之前加一手布局。只筛攻点，绝不截断守方的应手。
            // 先检查反冲四和关键防点，再验证远处的空点。预算耗尽一律返回未知。
            int setupWin(int side,long millis) {
                int foe=3-side;
                if (used<8 || millis<=0 || find(foe,FIVE)>=0 || find(foe,2*FOUR)>=0
                        || find(side,FIVE)>=0 || find(side,2*FOUR)>=0) return -1;
                long saved=deadline, now=System.nanoTime();
                deadline=now+Math.min(saved-now,millis*1_000_000L);
                final int plans=LIMIT-1, replies=LIMIT-2;
                try {
                    checkTime();
                    ensureProofTable();
                    int n=0;
                    long[] oldFour=forcing[side].clone(), oldAttack=attacks[side].clone();
                    for (int p=0;p<N;p++) {
                        if (stones[p]!=0 || neighbors[p]==0 || shape[side][p]>=THREE
                                || potential[side][p]<24) continue;
                        int fours=0, threats=0;
                        tacticalChange(p,side);
                        for (int w=0;w<4;w++) {
                            fours+=Long.bitCount(forcing[side][w]&~oldFour[w]);
                            threats+=Long.bitCount(attacks[side][w]&~oldAttack[w]);
                        }
                        tacticalChange(p,-side);
                        if (threats<2) continue;
                        int rank=350*fours+90*threats+potential[side][p]+Math.min(350,potential[foe][p]);
                        n=insert(plans,n,16,p,rank);
                    }
                    for (int depth=4;depth<=10;depth+=3) for (int i=0;i<n;i++) {
                        checkTime();
                        int p=order[plans][i];
                        tacticalChange(p,side);
                        try {
                            // 即使对方不下子也未找到杀法，跳过此点。
                            if (vct(side,0,depth)<0) continue;
                            int count=0;
                            for (int q=0;q<N;q++) if (stones[q]==0) {
                                int rank=tacticalRank(shape[foe][q])*2+tacticalRank(shape[side][q]);
                                count=insert(replies,count,N,q,rank);
                            }
                            boolean allLose=count>0;
                            for (int j=0;j<count;j++) {
                                int q=order[replies][j];
                                tacticalChange(q,foe);
                                try {
                                    if (vct(side,0,depth)<0) { allLose=false; break; }
                                } finally { tacticalChange(q,-foe); }
                            }
                            if (allLose) return p;
                        } finally { tacticalChange(p,-side); }
                    }
                } catch (Timeout incomplete) {
                    // 任意一条防守分支未算完，都不能宣告必胜。
                } finally { deadline=saved; }
                return -1;
            }

            boolean losesByForce(int side,int p,int depth,long millis) {
                if (refuted[p]) return true;
                if (millis<=0 || (examined[p]>=depth && depth<MAX_ATTACKS)) return false;
                change(p,side);
                try {
                    boolean loss=prove(3-side,depth,millis,examined[p]==0)>=0;
                    if (!loss && depth==MAX_ATTACKS)
                        loss=setupWin(3-side,longThink ? 1400 : 420)>=0;
                    examined[p]=Math.max(examined[p],finished);
                    if (loss) { refuted[p]=true; ++refutations; }
                    return loss;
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
                if (longThink) {
                    soft=used<=2 ? 5000 : used<=16 ? 40000 : 27000;
                    limit=used<=2 ? 9000 : used<=16 ? 64000 : 50000;
                }
                long now=System.nanoTime();
                softEnd=now+Math.min(until-now,soft*1_000_000L);
                hardEnd=now+Math.min(until-now,limit*1_000_000L);
                deadline=hardEnd;
            }

            // 并行复核只读根盘快照。复制战术表，避免并发写入时把另一个键的
            // 证明错配给本局面。PVS 的 history、killer、TT 仍由主线程独占。
            java.util.concurrent.FutureTask<int[]> pending;
            int pendingMove=-1;

            void stopAudit() {
                if (pending!=null) pending.cancel(true);
                pending=null;
                pendingMove=-1;
            }

            void prepareAudit(int side,int p,long reserve) {
                if (pendingMove==p) return;
                stopAudit();
                if (reserve<1_000_000_000L || proofKey==null || refuted[p] ||
                        Runtime.getRuntime().availableProcessors()<3 || !PARALLEL) return;
                final int[][] position=new int[SIZE][SIZE];
                for (int i=0;i<SIZE;i++) System.arraycopy(stones,i*SIZE,position[i],0,SIZE);
                final int prior=examined[p];
                final long[] pk=proofKey.clone();
                final short[] pr=proofResult.clone();
                pendingMove=p;
                pending=new java.util.concurrent.FutureTask<>(()->{
                    Engine other=new Engine(position,2,mode,longThink,moveNow);
                    Hard h=other.hard;
                    h.proofKey=pk; h.proofResult=pr;
                    h.examined[p]=prior;
                    other.deadline=System.nanoTime()+reserve;
                    long ms=Math.min(longThink ? 6500 : 3500,(reserve/1_000_000L)*4/5);
                    boolean lost=h.losesByForce(side,p,MAX_ATTACKS,ms);
                    return new int[]{lost ? 1 : 0,h.examined[p]};
                });
                launch(pending,"JS5e-review");
            }

            boolean reviewMove(int side,int p,long slice,long until) {
                if (p==pendingMove && pending!=null) {
                    try {
                        int[] result=pending.get(Math.max(0,until-System.nanoTime()),
                                java.util.concurrent.TimeUnit.NANOSECONDS);
                        if (result[0]!=0) {
                            refuted[p]=true;
                            ++refutations;
                        }
                        examined[p]=Math.max(examined[p],result[1]);
                        // 未证明输棋仍按 JS5 的未知结果处理，保留原有稳定候选回退。
                        return refuted[p];
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        return false;
                    } catch (java.util.concurrent.ExecutionException |
                             java.util.concurrent.CancellationException |
                             java.util.concurrent.TimeoutException ex) {
                        // 副线程不可用时仍由本线程进行原版复核。
                    } finally { stopAudit(); }
                }
                return losesByForce(side,p,MAX_ATTACKS,slice);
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
                for (int i=0;i<n;i++) {
                    int p=choices[i];
                    if (!refuted[p]) {
                        long remaining=(until-System.nanoTime())/1_000_000L;
                        if (remaining<=0 || Thread.currentThread().isInterrupted() || (moveNow!=null && moveNow.get())) return p;
                        long slice=Math.min(longThink ? 6500 : 3500,remaining*4/5);
                        if (!reviewMove(side,p,slice,until)) {
                            // 超时且深层突然改选时，保留此前经过更深入战术检查的稳定候选。
                            if (i==0 && examined[p]<MAX_ATTACKS && previousCount>=3
                                    && previous[previousCount-1]==p) {
                                int old=previous[previousCount-2];
                                if (old!=p && old==previous[previousCount-3] && !refuted[old]
                                        && examined[old]>examined[p]) return old;
                            }
                            return p;
                        }
                    }
                    if (examined[p]>examined[fallback]) fallback=p;
                }
                return fallback;
            }

            Point chooseHard(int side,long until,java.util.function.Consumer<List<Point>> report) {
                boolean mixed=mode==EngineMode.MIXED_V12;
                budget(side,until);
                rootCount=generate(side,0,1,-1,false);
                int best=rootCount>0 ? order[0][0] : find(3-side,2*FOUR);
                if (best<0) for (int p=0;p<N;p++) if (stones[p]==0) { best=p; break; }
                if (rootCount<2 || (used==1 && !longThink)) return point(best);
                int[] candidates=Arrays.copyOf(order[0],rootCount);
                int stable=0;
                long now=System.nanoTime();
                boolean audit=mixed && used>4;
                long reserve=audit ? Math.max(0,Math.min(longThink ? 8_000_000_000L : 4_500_000_000L,(until-now)/3)) : 0;
                long mainLimit=until-reserve;
                if (hardEnd-mainLimit>0) deadline=hardEnd=mainLimit;
                try {
                    checkTime();
                    if (mixed) {
                        // 主搜索预算的 40%，常规最多 3.4 秒，长考最多 8.5 秒，其余留给常规搜索。
                        long attackMs=Math.min(longThink ? 8500 : 3400,(hardEnd-System.nanoTime())/2_500_000L);
                        int kill=prove(side,MAX_ATTACKS,attackMs,true);
                        if (kill<0) kill=setupWin(side,Math.min(attackMs/3,longThink ? 2400 : 700));
                        if (kill>=0) return point(kill);
                        checkTime();
                        // 假设对手先行只用于排序，反杀判定必须在实际落子之后做。
                        opponentPlan=prove(3-side,7,150,false);
                    }
                    for (int p=0;p<N;p++) if (stones[p]==0 && neighbors[p]!=0) {
                        checkTime();
                        rootBonus[p]=afterMove(side,p);
                    }
                    rootCount=generate(side,0,1,-1,false);
                    candidates=Arrays.copyOf(order[0],rootCount);
                    best=candidates[0];
                    int max=mode==EngineMode.V3_COMPAT ? (longThink ? 11 : 9) : longThink ? 17 : 13;
                    for (int d=1;d<=max;d++) {
                        // 前一层的最优手可能成为最终选择。只有下一层确实开始时才并行复核。
                        if (audit && completedDepth>=9 && !refuted[best])
                            prepareAudit(side,best,reserve);
                        long layerStart=System.nanoTime();
                        int score=search(side,0,d,-INF,INF);
                        checkTime();
                        if (length[0]==0) break;
                        int p=pv[0][0];
                        if (audit && d>=3 && refutations<rootCount-1) {
                            int depth=d<6 ? 6 : d<9 ? 9 : longThink ? 15 : 12;
                            long ms=d<6 ? 90 : d<9 ? 240 : longThink ? 1000 : 450;
                            if (losesByForce(side,p,depth,ms)) {
                                if (refuted[best]) {
                                    for (int q:candidates) if (!refuted[q]) { best=q; break; }
                                }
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
                        if (now-softEnd>=0 && stable>=1) break;
                        if (stable>=2 && d>=5 && hardEnd-now<2*(now-layerStart)) break;
                        if (d>=5 && stable==0 && used>4 && hardEnd-now<1500000000L) {
                            deadline=hardEnd=now+Math.min(mainLimit-now,hardEnd-now+2000000000L);
                        }
                    }
                } catch (Timeout incomplete) {
                    // 仅使用最后完整层，未完成的搜索分支已全部回滚。
                }
                if (audit && !Thread.currentThread().isInterrupted() && (moveNow==null || !moveNow.get())) {
                    now=System.nanoTime();
                    int chosen=review(side,best,candidates,now+Math.min(until-now,reserve));
                    if (chosen!=best && report!=null) report.accept(Collections.singletonList(point(chosen)));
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
            ++nodes;
            checkTime();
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
            if (depth<=-extension) return staticScore(side);
            long key=hash^(side==WHITE ? Patterns.whiteTurn : 0);
            int slot=(int)(key^(key>>>32))&MASK;
            int hint=-1, original=alpha;
            if (ttFlag[slot]!=0 && ttKey[slot]==key) {
                hint=ttMove[slot];
                if (depth>0 && ttDepth[slot]>=depth && ply>0) {
                    int v=ttValue[slot], flag=ttFlag[slot];
                    if (flag==EXACT || (flag==LOWER && v>=beta) || (flag==UPPER && v<=alpha))
                        return single(ply,hint,v);
                }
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
            boolean reduce=hard!=null && mode==EngineMode.MIXED_V12 && depth>=3
                    && ply>0 && block<0 && find(foe,2*FOUR)<0;
            for (int i=0;i<n;i++) {
                int p=order[ply][i], score;
                // 只对排序靠后的安静着法缩减，威胁、强防、主线与杀手不减。
                int reduction=0;
                if (reduce && i>=4 && p!=hint && p!=killer[ply] &&
                        shape[side][p]<THREE && shape[foe][p]<THREE) {
                    reduction=depth>=6 && i>=8 && beta==alpha+1 ? 2 : 1;
                }
                change(p,side);
                try {
                    if (i==0 || mode==EngineMode.V3_COMPAT) {
                        score=-search(foe,ply+1,depth-1,-beta,-alpha);
                    } else {
                        score=-search(foe,ply+1,depth-1-reduction,-alpha-1,-alpha);
                        if (reduction>0 && score>alpha)
                            score=-search(foe,ply+1,depth-1,-alpha-1,-alpha);
                        if (score>alpha && score<beta)
                            score=-search(foe,ply+1,depth-1,-beta,-alpha);
                    }
                } finally { change(p,-side); }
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
            // 同一搜索内棋子数唯一确定 ply，故 mate 分无需跨根换算。
            if (depth>0 && (ttFlag[slot]==0 || depth>=ttDepth[slot])) {
                ttKey[slot]=key; ttDepth[slot]=(byte)depth;
                ttValue[slot]=best; ttMove[slot]=bestMove;
                ttFlag[slot]=(byte)(best<=original ? UPPER : best>=beta ? LOWER : EXACT);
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
                try { return hard.chooseHard(side,until,report); }
                finally { hard.stopAudit(); }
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
        SwingUtilities.invokeLater(() -> new GomokuGUIadvanced_v12JS5e().setVisible(true));
    }
}
