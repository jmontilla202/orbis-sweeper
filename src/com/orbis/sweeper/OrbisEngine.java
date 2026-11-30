package com.orbis.sweeper;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure bar-by-bar state machine for the Orbis Sweeper morning playbook:
 *  1. 15m Opening Range Breakout (Break & Retest with VWAP alignment)
 *  2. Liquidity Sweep (Sweep -> Reclaim -> Retest) of ONH/ONL, 15m ORH/ORL, IBH/IBL
 *  3. Premarket metrics, objective directional bias, and A/B/C morning grading.
 *
 * Zero MotiveWave SDK dependencies for deterministic standalone testing.
 */
public final class OrbisEngine {

  public static final ZoneId NY_ZONE = ZoneId.of("America/New_York");

  public enum Grade { A, B, C }
  public enum Bias { BULL, BEAR, NEUTRAL }
  public enum SetupType { NONE, ORB_LONG, ORB_SHORT, SWEEP_LONG, SWEEP_SHORT }
  public enum NewsMode { NONE, N0945, N1000, BOTH }
  public enum SweepEntryMode { RETEST, RECLAIM }
  public enum OpenVsPrior { UNKNOWN, ABOVE_PDH, INSIDE_PD, BELOW_PDL }

  public enum SweepLevel {
    NONE("", false),
    ONH("ONH", true),
    ONL("ONL", false),
    ORH("ORH", true),
    ORL("ORL", false),
    IBH("IBH", true),
    IBL("IBL", false);

    public final String tag;
    public final boolean isHigh;

    SweepLevel(String tag, boolean isHigh) {
      this.tag = tag;
      this.isHigh = isHigh;
    }
  }

  public static final class Config {
    public double tickSize = 0.25;

    // Session schedule (NY ET minutes from midnight)
    public int globexOpenMin = 18 * 60;
    public int rthOpenMin = 9 * 60 + 30;
    public int orMinutes = 15;
    public int ibMinutes = 60;
    public int windowEndMin = 11 * 60 + 30;
    public int rthCloseMin = 16 * 60;

    // News blackout
    public NewsMode newsMode = NewsMode.NONE;
    public int newsPreMin = 2;
    public int newsPostMin = 5;
    public boolean holdOrbBeforeNews = true;

    // Premarket / environment metrics
    public int adrLookbackDays = 14;
    public double onExhaustedPct = 0.65;
    public double orWidePct = 0.60;
    public double orCompressedPct = 0.35;
    public double orMaxPoints = 0.0; // 0 = auto via ADR %
    public double orChopOverlapThresh = 0.62;
    public boolean skipOrbOnChop = true;
    public int vwapSlopeBars = 5;
    public double vwapFlatAtrRatio = 0.06;

    // Setup 1: 15m ORB Break & Retest
    public boolean enableOrb = true;
    public int orbDispTicks = 2;
    public double orbDispBodyRatio = 0.45;
    public int orbRetestWindowBars = 12;
    public double orbRetestZoneAtr = 0.35;
    public double orbRetestTolAtr = 0.25;
    public boolean orbRequireVwapAlign = true;
    public double orbTargetMult = 2.0;

    // Setup 2: Liquidity Sweeps (ONH/ONL, ORH/ORL, IBH/IBL)
    public boolean enableSweep = true;
    public boolean sweepOn = true;
    public boolean sweepOr = true;
    public boolean sweepIb = true;
    public SweepEntryMode sweepEntryMode = SweepEntryMode.RETEST;
    public int sweepMinTicks = 2;
    public double sweepMaxAtr = 1.8;
    public int sweepMaxBars = 3;
    public int sweepRetestBars = 6;
    public double sweepRetestZoneAtr = 0.45;
    public int sweepStopBufferTicks = 2;
    public double sweepMinRr = 1.0;

    // Discipline & Grade filters
    public boolean suppressOnGradeC = true;
    public int maxSignalsPerDay = 0; // 0 = unlimited; set 2 for hard cap

    public Config copy() {
      Config c = new Config();
      c.tickSize = tickSize;
      c.globexOpenMin = globexOpenMin;
      c.rthOpenMin = rthOpenMin;
      c.orMinutes = orMinutes;
      c.ibMinutes = ibMinutes;
      c.windowEndMin = windowEndMin;
      c.rthCloseMin = rthCloseMin;
      c.newsMode = newsMode;
      c.newsPreMin = newsPreMin;
      c.newsPostMin = newsPostMin;
      c.holdOrbBeforeNews = holdOrbBeforeNews;
      c.adrLookbackDays = adrLookbackDays;
      c.onExhaustedPct = onExhaustedPct;
      c.orWidePct = orWidePct;
      c.orCompressedPct = orCompressedPct;
      c.orMaxPoints = orMaxPoints;
      c.orChopOverlapThresh = orChopOverlapThresh;
      c.skipOrbOnChop = skipOrbOnChop;
      c.vwapSlopeBars = vwapSlopeBars;
      c.vwapFlatAtrRatio = vwapFlatAtrRatio;
      c.enableOrb = enableOrb;
      c.orbDispTicks = orbDispTicks;
      c.orbDispBodyRatio = orbDispBodyRatio;
      c.orbRetestWindowBars = orbRetestWindowBars;
      c.orbRetestZoneAtr = orbRetestZoneAtr;
      c.orbRetestTolAtr = orbRetestTolAtr;
      c.orbRequireVwapAlign = orbRequireVwapAlign;
      c.orbTargetMult = orbTargetMult;
      c.enableSweep = enableSweep;
      c.sweepOn = sweepOn;
      c.sweepOr = sweepOr;
      c.sweepIb = sweepIb;
      c.sweepEntryMode = sweepEntryMode;
      c.sweepMinTicks = sweepMinTicks;
      c.sweepMaxAtr = sweepMaxAtr;
      c.sweepMaxBars = sweepMaxBars;
      c.sweepRetestBars = sweepRetestBars;
      c.sweepRetestZoneAtr = sweepRetestZoneAtr;
      c.sweepStopBufferTicks = sweepStopBufferTicks;
      c.sweepMinRr = sweepMinRr;
      c.suppressOnGradeC = suppressOnGradeC;
      c.maxSignalsPerDay = maxSignalsPerDay;
      return c;
    }
  }

  /** Key level summary for a single trading day (used for clean chart lines). */
  public static final class SessionLevels {
    public long epochDay;
    public long onStartTime, onEndTime;
    public double onh = Double.NaN, onl = Double.NaN;
    public long orStartTime, orLockTime;
    public double orh = Double.NaN, orl = Double.NaN;
    public long ibStartTime, ibLockTime;
    public double ibh = Double.NaN, ibl = Double.NaN;
    public long rthStartTime, lastBarTime;
    public boolean hasOn, orLocked, ibLocked;

    SessionLevels copy() {
      SessionLevels s = new SessionLevels();
      s.epochDay = epochDay;
      s.onStartTime = onStartTime;
      s.onEndTime = onEndTime;
      s.onh = onh;
      s.onl = onl;
      s.orStartTime = orStartTime;
      s.orLockTime = orLockTime;
      s.orh = orh;
      s.orl = orl;
      s.ibStartTime = ibStartTime;
      s.ibLockTime = ibLockTime;
      s.ibh = ibh;
      s.ibl = ibl;
      s.rthStartTime = rthStartTime;
      s.lastBarTime = lastBarTime;
      s.hasOn = hasOn;
      s.orLocked = orLocked;
      s.ibLocked = ibLocked;
      return s;
    }
  }

  /** Per-bar output snapshot. */
  public static final class Out {
    public long tradingDayEpochDay;
    public int minuteOfDay;
    public boolean inRth, inPrimeWindow, inNewsBlackout, pastCutoff;
    public boolean hasOn, orLocked, ibLocked, hasPriorDay;

    // Levels & series
    public double onh = Double.NaN, onl = Double.NaN, onMid = Double.NaN;
    public double orh = Double.NaN, orl = Double.NaN, orMid = Double.NaN;
    public double ibh = Double.NaN, ibl = Double.NaN;
    public double pdh = Double.NaN, pdl = Double.NaN, pdc = Double.NaN;
    public double vwap = Double.NaN, atr = Double.NaN, adr = Double.NaN;

    // Premarket & opening metrics
    public double onRange = Double.NaN, onAdrPct = Double.NaN, onClv = Double.NaN;
    public double gapPts = Double.NaN;
    public OpenVsPrior openVsPrior = OpenVsPrior.UNKNOWN;
    public double orRange = Double.NaN, orAdrPct = Double.NaN, orOverlap = Double.NaN;
    public boolean onExhausted, orWide, orCompressed, orChoppy;

    // Bias & Grade
    public Bias bias = Bias.NEUTRAL;
    public int biasScore;
    public double vwapSlopeNorm;
    public boolean vwapFlat, aboveVwap;
    public Grade grade = Grade.B;
    public String gradeReason = "";
    public String playbookLean = "";
    public String watchStatus = "Idle";

    // Signal output (only populated on confirmed bar triggers)
    public SetupType setupType = SetupType.NONE;
    public SweepLevel sweepLevel = SweepLevel.NONE;
    public String levelLabel = "";
    public double entryPrice = Double.NaN;
    public double stopPrice = Double.NaN;
    public double targetPrice = Double.NaN;
    public double rr = Double.NaN;
    public int daySignalCount;
    public boolean suppressedByGradeC, suppressedByCap;
  }

  // Sweep state machine per level slot
  private static final int SWP_IDLE = 0;
  private static final int SWP_SWEPT = 1;
  private static final int SWP_RECLAIMED = 2;

  private static final class SweepSlot {
    int phase = SWP_IDLE;
    double extreme = Double.NaN;
    int sweepStartBar = -1;
    int reclaimBar = -1;
    int outsideRun = 0;
    boolean firedToday = false;
    boolean wasInside = true;

    void reset() {
      phase = SWP_IDLE;
      extreme = Double.NaN;
      sweepStartBar = -1;
      reclaimBar = -1;
      outsideRun = 0;
      firedToday = false;
      wasInside = true;
    }

    void copyFrom(SweepSlot o) {
      phase = o.phase;
      extreme = o.extreme;
      sweepStartBar = o.sweepStartBar;
      reclaimBar = o.reclaimBar;
      outsideRun = o.outsideRun;
      firedToday = o.firedToday;
      wasInside = o.wasInside;
    }
  }

  private static final int ORB_IDLE = 0;
  private static final int ORB_WAIT_LONG = 1;
  private static final int ORB_WAIT_SHORT = 2;

  private static final int MAX_ADR_HIST = 64;
  private static final int MAX_VWAP_HIST = 32;

  private static final class State {
    int barCount = 0;
    double prevClose = Double.NaN;
    double atr = Double.NaN;
    double ema50 = Double.NaN;
    double prevEma50 = Double.NaN;

    // Rolling daily RTH ranges for ADR
    final double[] dailyRanges = new double[MAX_ADR_HIST];
    int dailyRangeCount = 0;
    int dailyRangeHead = 0;

    // Prior completed RTH day
    double pdh = Double.NaN, pdl = Double.NaN, pdc = Double.NaN;
    boolean hasPriorDay = false;

    // Current trading day tracking
    long currentEpochDay = Long.MIN_VALUE;
    boolean hasOn = false;
    double onh = Double.NaN, onl = Double.NaN, onOpen = Double.NaN, onClose = Double.NaN;
    double onPvSum = 0.0, onVolSum = 0.0;
    long onStartTime = 0, onEndTime = 0;

    // Current RTH session
    boolean rthStarted = false;
    double rthOpen = Double.NaN, rthHigh = Double.NaN, rthLow = Double.NaN, rthClose = Double.NaN;
    long rthStartTime = 0, lastBarTime = 0;
    double rthPvSum = 0.0, rthVolSum = 0.0;
    final double[] vwapHist = new double[MAX_VWAP_HIST];
    int vwapHistCount = 0;

    // 15m Opening Range
    boolean orStarted = false, orLocked = false;
    double orh = Double.NaN, orl = Double.NaN, orOpen = Double.NaN, orClose = Double.NaN;
    long orStartTime = 0, orLockTime = 0;
    int orBars = 0;
    double prevOrHigh = Double.NaN, prevOrLow = Double.NaN;
    double orOverlapSum = 0.0;
    int orOverlapCount = 0;
    double orOverlapAvg = Double.NaN;
    boolean orChoppy = false;

    // 60m Initial Balance
    boolean ibStarted = false, ibLocked = false;
    double ibh = Double.NaN, ibl = Double.NaN;
    long ibStartTime = 0, ibLockTime = 0;

    // ORB state machine
    int orbPhase = ORB_IDLE;
    int orbBreakBar = -1;
    boolean orbLongFired = false;
    boolean orbShortFired = false;

    // 6 Sweep slots: 0=ONH, 1=ONL, 2=ORH, 3=ORL, 4=IBH, 5=IBL
    final SweepSlot[] sweeps = new SweepSlot[6];

    // Signal counter for current day
    int daySignalCount = 0;

    State() {
      for (int i = 0; i < 6; i++) sweeps[i] = new SweepSlot();
    }

    void resetAll() {
      barCount = 0;
      prevClose = Double.NaN;
      atr = Double.NaN;
      ema50 = Double.NaN;
      prevEma50 = Double.NaN;
      dailyRangeCount = 0;
      dailyRangeHead = 0;
      pdh = pdl = pdc = Double.NaN;
      hasPriorDay = false;
      currentEpochDay = Long.MIN_VALUE;
      resetDay(Long.MIN_VALUE);
    }

    void resetDay(long epochDay) {
      currentEpochDay = epochDay;
      hasOn = false;
      onh = onl = onOpen = onClose = Double.NaN;
      onPvSum = onVolSum = 0.0;
      onStartTime = onEndTime = 0;
      rthStarted = false;
      rthOpen = rthHigh = rthLow = rthClose = Double.NaN;
      rthStartTime = lastBarTime = 0;
      rthPvSum = rthVolSum = 0.0;
      vwapHistCount = 0;
      orStarted = orLocked = false;
      orh = orl = orOpen = orClose = Double.NaN;
      orStartTime = orLockTime = 0;
      orBars = 0;
      prevOrHigh = prevOrLow = Double.NaN;
      orOverlapSum = 0.0;
      orOverlapCount = 0;
      orOverlapAvg = Double.NaN;
      orChoppy = false;
      ibStarted = ibLocked = false;
      ibh = ibl = Double.NaN;
      ibStartTime = ibLockTime = 0;
      orbPhase = ORB_IDLE;
      orbBreakBar = -1;
      orbLongFired = false;
      orbShortFired = false;
      for (int i = 0; i < 6; i++) sweeps[i].reset();
      daySignalCount = 0;
    }

    void pushDailyRange(double range, int lookback) {
      if (Double.isNaN(range) || range <= 0.0) return;
      int cap = Math.max(1, Math.min(lookback, MAX_ADR_HIST));
      dailyRanges[dailyRangeHead] = range;
      dailyRangeHead = (dailyRangeHead + 1) % cap;
      if (dailyRangeCount < cap) dailyRangeCount++;
    }

    double currentAdr(int lookback) {
      int cap = Math.max(1, Math.min(lookback, MAX_ADR_HIST));
      int n = Math.min(dailyRangeCount, cap);
      if (n <= 0) return Double.NaN;
      double sum = 0.0;
      for (int i = 0; i < n; i++) sum += dailyRanges[i];
      return sum / n;
    }

    void pushVwap(double v) {
      if (Double.isNaN(v)) return;
      if (vwapHistCount < MAX_VWAP_HIST) {
        vwapHist[vwapHistCount++] = v;
      } else {
        System.arraycopy(vwapHist, 1, vwapHist, 0, MAX_VWAP_HIST - 1);
        vwapHist[MAX_VWAP_HIST - 1] = v;
      }
    }

    void copyFrom(State o) {
      barCount = o.barCount;
      prevClose = o.prevClose;
      atr = o.atr;
      ema50 = o.ema50;
      prevEma50 = o.prevEma50;
      System.arraycopy(o.dailyRanges, 0, dailyRanges, 0, MAX_ADR_HIST);
      dailyRangeCount = o.dailyRangeCount;
      dailyRangeHead = o.dailyRangeHead;
      pdh = o.pdh;
      pdl = o.pdl;
      pdc = o.pdc;
      hasPriorDay = o.hasPriorDay;
      currentEpochDay = o.currentEpochDay;
      hasOn = o.hasOn;
      onh = o.onh;
      onl = o.onl;
      onOpen = o.onOpen;
      onClose = o.onClose;
      onPvSum = o.onPvSum;
      onVolSum = o.onVolSum;
      onStartTime = o.onStartTime;
      onEndTime = o.onEndTime;
      rthStarted = o.rthStarted;
      rthOpen = o.rthOpen;
      rthHigh = o.rthHigh;
      rthLow = o.rthLow;
      rthClose = o.rthClose;
      rthStartTime = o.rthStartTime;
      lastBarTime = o.lastBarTime;
      rthPvSum = o.rthPvSum;
      rthVolSum = o.rthVolSum;
      System.arraycopy(o.vwapHist, 0, vwapHist, 0, MAX_VWAP_HIST);
      vwapHistCount = o.vwapHistCount;
      orStarted = o.orStarted;
      orLocked = o.orLocked;
      orh = o.orh;
      orl = o.orl;
      orOpen = o.orOpen;
      orClose = o.orClose;
      orStartTime = o.orStartTime;
      orLockTime = o.orLockTime;
      orBars = o.orBars;
      prevOrHigh = o.prevOrHigh;
      prevOrLow = o.prevOrLow;
      orOverlapSum = o.orOverlapSum;
      orOverlapCount = o.orOverlapCount;
      orOverlapAvg = o.orOverlapAvg;
      orChoppy = o.orChoppy;
      ibStarted = o.ibStarted;
      ibLocked = o.ibLocked;
      ibh = o.ibh;
      ibl = o.ibl;
      ibStartTime = o.ibStartTime;
      ibLockTime = o.ibLockTime;
      orbPhase = o.orbPhase;
      orbBreakBar = o.orbBreakBar;
      orbLongFired = o.orbLongFired;
      orbShortFired = o.orbShortFired;
      for (int i = 0; i < 6; i++) sweeps[i].copyFrom(o.sweeps[i]);
      daySignalCount = o.daySignalCount;
    }

    SessionLevels toLevels() {
      SessionLevels sl = new SessionLevels();
      sl.epochDay = currentEpochDay;
      sl.onStartTime = onStartTime;
      sl.onEndTime = onEndTime;
      sl.onh = onh;
      sl.onl = onl;
      sl.orStartTime = orStartTime;
      sl.orLockTime = orLockTime;
      sl.orh = orh;
      sl.orl = orl;
      sl.ibStartTime = ibStartTime;
      sl.ibLockTime = ibLockTime;
      sl.ibh = ibh;
      sl.ibl = ibl;
      sl.rthStartTime = rthStartTime;
      sl.lastBarTime = lastBarTime;
      sl.hasOn = hasOn;
      sl.orLocked = orLocked;
      sl.ibLocked = ibLocked;
      return sl;
    }
  }

  private Config cfg;
  private final State committed = new State();
  private final State scratch = new State();
  private int lastCommittedIdx = -1;
  private final List<SessionLevels> completedSessions = new ArrayList<>();
  private SessionLevels liveLevels = null;

  // Optional external daily history seed (survives reset())
  private double[] seedRanges = null;
  private double seedPdh = Double.NaN, seedPdl = Double.NaN, seedPdc = Double.NaN;

  public OrbisEngine(Config cfg) {
    this.cfg = cfg.copy();
  }

  public void setConfig(Config cfg) {
    this.cfg = cfg.copy();
  }

  public Config config() {
    return cfg;
  }

  public int lastCommittedIndex() {
    return lastCommittedIdx;
  }

  /**
   * Optional seed from daily bars so ADR(14) and PDH/PDL/PDC are accurate even
   * when an intraday chart only loads 1-3 days of bars.
   */
  public void setDailySeed(double[] ranges, double pdh, double pdl, double pdc) {
    this.seedRanges = (ranges == null) ? null : ranges.clone();
    this.seedPdh = pdh;
    this.seedPdl = pdl;
    this.seedPdc = pdc;
  }

  public void reset() {
    committed.resetAll();
    scratch.resetAll();
    lastCommittedIdx = -1;
    completedSessions.clear();
    liveLevels = null;
    applyDailySeed(committed);
  }

  private void applyDailySeed(State s) {
    if (seedRanges != null) {
      for (double r : seedRanges) s.pushDailyRange(r, cfg.adrLookbackDays);
    }
    if (!Double.isNaN(seedPdh) && !Double.isNaN(seedPdl) && !Double.isNaN(seedPdc)) {
      s.pdh = seedPdh;
      s.pdl = seedPdl;
      s.pdc = seedPdc;
      s.hasPriorDay = true;
    }
  }

  /** Returns all completed sessions plus the current live session levels. */
  public List<SessionLevels> allSessionLevels() {
    List<SessionLevels> list = new ArrayList<>(completedSessions.size() + 1);
    for (SessionLevels s : completedSessions) list.add(s.copy());
    if (liveLevels != null) list.add(liveLevels.copy());
    return list;
  }

  public SessionLevels currentSessionLevels() {
    return liveLevels == null ? null : liveLevels.copy();
  }

  /**
   * Process bar at {@code index}. Confirmed bars ({@code complete == true})
   * permanently advance state; forming bars ({@code complete == false}) run on
   * a scratch copy so live ticks never corrupt cumulative state.
   */
  public Out process(int index, long timeMs, double open, double high, double low,
                     double close, double volume, boolean complete) {
    if (complete) {
      Out out = step(committed, timeMs, open, high, low, close, volume, true, true);
      lastCommittedIdx = index;
      liveLevels = committed.toLevels();
      return out;
    } else {
      scratch.copyFrom(committed);
      Out out = step(scratch, timeMs, open, high, low, close, volume, false, false);
      liveLevels = scratch.toLevels();
      return out;
    }
  }

  // -------------------------------------------------------------------------
  // Core deterministic step
  // -------------------------------------------------------------------------

  private Out step(State s, long timeMs, double open, double high, double low,
                   double close, double volume, boolean complete, boolean recordHistory) {
    ZonedDateTime ny = Instant.ofEpochMilli(timeMs).atZone(NY_ZONE);
    int minuteOfDay = ny.getHour() * 60 + ny.getMinute();
    LocalDate tradeDate = (minuteOfDay >= cfg.globexOpenMin)
        ? ny.toLocalDate().plusDays(1)
        : ny.toLocalDate();
    long epochDay = tradeDate.toEpochDay();

    // Roll trading day on Globex open (18:00 ET) or date advance
    if (s.currentEpochDay == Long.MIN_VALUE) {
      s.resetDay(epochDay);
    } else if (epochDay != s.currentEpochDay) {
      finalizePreviousDay(s, recordHistory);
      s.resetDay(epochDay);
    }

    s.barCount++;
    s.lastBarTime = timeMs;

    // Wilder ATR(14) + EMA(50)
    double tr = Double.isNaN(s.prevClose)
        ? (high - low)
        : Math.max(high - low, Math.max(Math.abs(high - s.prevClose), Math.abs(low - s.prevClose)));
    if (Double.isNaN(s.atr)) {
      s.atr = tr;
    } else {
      s.atr = (s.atr * 13.0 + tr) / 14.0;
    }
    s.prevEma50 = s.ema50;
    if (Double.isNaN(s.ema50)) {
      s.ema50 = close;
    } else {
      double k = 2.0 / 51.0;
      s.ema50 = s.ema50 + k * (close - s.ema50);
    }

    int orEndMin = cfg.rthOpenMin + cfg.orMinutes;
    int ibEndMin = cfg.rthOpenMin + cfg.ibMinutes;
    boolean isOvernight = (minuteOfDay >= cfg.globexOpenMin) || (minuteOfDay < cfg.rthOpenMin);
    boolean inRth = (minuteOfDay >= cfg.rthOpenMin) && (minuteOfDay < cfg.rthCloseMin);
    boolean inOr = inRth && (minuteOfDay < orEndMin);
    boolean inIb = inRth && (minuteOfDay < ibEndMin);
    boolean inPrimeWindow = inRth && (minuteOfDay < cfg.windowEndMin);
    boolean pastCutoff = inRth && (minuteOfDay >= cfg.windowEndMin);
    boolean inNewsBlackout = isNewsBlackout(minuteOfDay);

    double vol = (volume > 0.0) ? volume : 1.0;
    double typical = (high + low + close) / 3.0;

    // 1. Overnight tracking (18:00 ET -> 09:30 ET)
    if (isOvernight) {
      if (!s.hasOn) {
        s.hasOn = true;
        s.onh = high;
        s.onl = low;
        s.onOpen = open;
        s.onStartTime = timeMs;
      } else {
        if (high > s.onh) s.onh = high;
        if (low < s.onl) s.onl = low;
      }
      s.onClose = close;
      s.onEndTime = timeMs;
      s.onPvSum += typical * vol;
      s.onVolSum += vol;
    }

    // 2. RTH tracking (09:30 ET -> 16:00 ET)
    if (inRth) {
      if (!s.rthStarted) {
        s.rthStarted = true;
        s.rthOpen = open;
        s.rthHigh = high;
        s.rthLow = low;
        s.rthStartTime = timeMs;
      } else {
        if (high > s.rthHigh) s.rthHigh = high;
        if (low < s.rthLow) s.rthLow = low;
      }
      s.rthClose = close;
      s.rthPvSum += typical * vol;
      s.rthVolSum += vol;
      double rthVwap = s.rthPvSum / s.rthVolSum;
      s.pushVwap(rthVwap);

      // 15m Opening Range
      if (inOr) {
        if (!s.orStarted) {
          s.orStarted = true;
          s.orh = high;
          s.orl = low;
          s.orOpen = open;
          s.orStartTime = timeMs;
        } else {
          if (high > s.orh) s.orh = high;
          if (low < s.orl) s.orl = low;
          // Track bar-to-bar overlap inside 15m OR to detect sloppy chop
          double overlap = Math.max(0.0, Math.min(high, s.prevOrHigh) - Math.max(low, s.prevOrLow));
          double union = Math.max(high, s.prevOrHigh) - Math.min(low, s.prevOrLow);
          if (union > 0.0) {
            s.orOverlapSum += (overlap / union);
            s.orOverlapCount++;
          }
        }
        s.orClose = close;
        s.prevOrHigh = high;
        s.prevOrLow = low;
        s.orBars++;
      } else if (s.orStarted && !s.orLocked) {
        lockOpeningRange(s, timeMs);
      }

      // 60m Initial Balance
      if (inIb) {
        if (!s.ibStarted) {
          s.ibStarted = true;
          s.ibh = high;
          s.ibl = low;
          s.ibStartTime = timeMs;
        } else {
          if (high > s.ibh) s.ibh = high;
          if (low < s.ibl) s.ibl = low;
        }
      } else if (s.ibStarted && !s.ibLocked) {
        s.ibLocked = true;
        s.ibLockTime = timeMs;
      }
    }

    // 3. Metrics computation
    Out out = new Out();
    out.tradingDayEpochDay = epochDay;
    out.minuteOfDay = minuteOfDay;
    out.inRth = inRth;
    out.inPrimeWindow = inPrimeWindow;
    out.inNewsBlackout = inNewsBlackout;
    out.pastCutoff = pastCutoff;
    out.hasOn = s.hasOn;
    out.orLocked = s.orLocked;
    out.ibLocked = s.ibLocked;
    out.hasPriorDay = s.hasPriorDay;

    out.onh = s.onh;
    out.onl = s.onl;
    out.onMid = s.hasOn ? 0.5 * (s.onh + s.onl) : Double.NaN;
    out.orh = s.orh;
    out.orl = s.orl;
    out.orMid = s.orStarted ? 0.5 * (s.orh + s.orl) : Double.NaN;
    out.ibh = s.ibh;
    out.ibl = s.ibl;
    out.pdh = s.pdh;
    out.pdl = s.pdl;
    out.pdc = s.pdc;
    out.atr = s.atr;
    double adr = s.currentAdr(cfg.adrLookbackDays);
    out.adr = adr;

    double vwap = inRth
        ? (s.rthVolSum > 0.0 ? s.rthPvSum / s.rthVolSum : Double.NaN)
        : (s.onVolSum > 0.0 ? s.onPvSum / s.onVolSum : Double.NaN);
    out.vwap = vwap;
    out.aboveVwap = !Double.isNaN(vwap) && close >= vwap;

    // VWAP slope normalized by ATR
    double vwapSlopeNorm = 0.0;
    if (inRth && s.vwapHistCount >= 2 && s.atr > 0.0) {
      int look = Math.min(cfg.vwapSlopeBars, s.vwapHistCount - 1);
      double vNow = s.vwapHist[s.vwapHistCount - 1];
      double vPrev = s.vwapHist[s.vwapHistCount - 1 - look];
      vwapSlopeNorm = (vNow - vPrev) / (s.atr * Math.max(1, look) * 0.25);
    }
    out.vwapSlopeNorm = vwapSlopeNorm;
    out.vwapFlat = Math.abs(vwapSlopeNorm) < cfg.vwapFlatAtrRatio;

    // Overnight metrics
    if (s.hasOn) {
      out.onRange = s.onh - s.onl;
      if (!Double.isNaN(adr) && adr > 0.0) {
        out.onAdrPct = out.onRange / adr;
        out.onExhausted = out.onAdrPct >= cfg.onExhaustedPct;
      }
      double refPrice = s.rthStarted ? s.rthOpen : close;
      out.onClv = (out.onRange > 0.0) ? clamp01((refPrice - s.onl) / out.onRange) : 0.5;
    }

    // Gap & open vs prior RTH day
    if (s.hasPriorDay) {
      double refOpen = s.rthStarted ? s.rthOpen : close;
      out.gapPts = refOpen - s.pdc;
      if (refOpen > s.pdh) out.openVsPrior = OpenVsPrior.ABOVE_PDH;
      else if (refOpen < s.pdl) out.openVsPrior = OpenVsPrior.BELOW_PDL;
      else out.openVsPrior = OpenVsPrior.INSIDE_PD;
    }

    // 15m OR metrics
    if (s.orStarted) {
      out.orRange = s.orh - s.orl;
      if (!Double.isNaN(adr) && adr > 0.0) {
        out.orAdrPct = out.orRange / adr;
        out.orWide = out.orAdrPct >= cfg.orWidePct;
        out.orCompressed = out.orAdrPct <= cfg.orCompressedPct;
      }
      if (cfg.orMaxPoints > 0.0 && out.orRange >= cfg.orMaxPoints) {
        out.orWide = true;
      }
      out.orOverlap = s.orOverlapAvg;
      out.orChoppy = s.orChoppy;
    }

    // 4. Objective Directional Bias (-4..+4)
    int score = 0;
    if (!Double.isNaN(vwap)) {
      if (close > vwap) score++;
      else if (close < vwap) score--;
    }
    if (!out.vwapFlat) {
      score += (vwapSlopeNorm > 0.0) ? 1 : -1;
    }
    if (s.hasOn && !Double.isNaN(out.onMid)) {
      if (close > out.onMid) score++;
      else if (close < out.onMid) score--;
    } else if (s.hasPriorDay && !Double.isNaN(out.gapPts) && s.atr > 0.0) {
      if (out.gapPts > 0.15 * s.atr) score++;
      else if (out.gapPts < -0.15 * s.atr) score--;
    }
    if (s.orLocked) {
      if (close > s.orh) score++;
      else if (close < s.orl) score--;
    } else if (!Double.isNaN(s.ema50) && !Double.isNaN(s.prevEma50)) {
      if (close > s.ema50 && s.ema50 >= s.prevEma50) score++;
      else if (close < s.ema50 && s.ema50 <= s.prevEma50) score--;
    }
    out.biasScore = score;
    out.bias = (score >= 2) ? Bias.BULL : (score <= -2 ? Bias.BEAR : Bias.NEUTRAL);

    // 5. Morning Environment Grade (A / B / C) + Playbook Lean
    boolean holdOrbPreNews = shouldHoldOrbForUpcomingNews(minuteOfDay);
    boolean orbEnvironmentOk = !out.orWide && !out.onExhausted
        && !(cfg.skipOrbOnChop && out.orChoppy) && !holdOrbPreNews;
    evaluateGradeAndLean(s, out, inRth, inPrimeWindow, inNewsBlackout, pastCutoff,
        holdOrbPreNews, orbEnvironmentOk);

    // 6. Setup State Machines (RTH Prime Window)
    if (inRth) {
      evaluateOrb(s, out, open, high, low, close, vwap, inPrimeWindow, inNewsBlackout,
          orbEnvironmentOk, complete);
      evaluateSweeps(s, out, open, high, low, close, vwap, inPrimeWindow, inNewsBlackout, complete);
    }

    out.watchStatus = buildWatchStatus(s, out, inRth, inPrimeWindow, inNewsBlackout, pastCutoff);
    out.daySignalCount = s.daySignalCount;

    s.prevClose = close;
    return out;
  }

  private void finalizePreviousDay(State s, boolean recordHistory) {
    if (s.rthStarted && !Double.isNaN(s.rthHigh) && !Double.isNaN(s.rthLow)) {
      s.pdh = s.rthHigh;
      s.pdl = s.rthLow;
      s.pdc = s.rthClose;
      s.hasPriorDay = true;
      s.pushDailyRange(s.rthHigh - s.rthLow, cfg.adrLookbackDays);
    }
    if (recordHistory && s.currentEpochDay != Long.MIN_VALUE && (s.hasOn || s.rthStarted)) {
      completedSessions.add(s.toLevels());
    }
  }

  private void lockOpeningRange(State s, long timeMs) {
    s.orLocked = true;
    s.orLockTime = timeMs;
    if (s.orOverlapCount >= 2) {
      s.orOverlapAvg = s.orOverlapSum / s.orOverlapCount;
      double range = s.orh - s.orl;
      double netBody = Math.abs(s.orClose - s.orOpen);
      double netRatio = (range > 0.0) ? (netBody / range) : 0.0;
      // Sloppy two-sided overlapping candles: high bar overlap AND weak net displacement
      s.orChoppy = (s.orOverlapAvg >= cfg.orChopOverlapThresh) && (netRatio < 0.35);
    } else {
      s.orOverlapAvg = Double.NaN;
      s.orChoppy = false;
    }
  }

  private boolean isNewsBlackout(int minuteOfDay) {
    if (cfg.newsMode == NewsMode.NONE) return false;
    boolean n945 = (cfg.newsMode == NewsMode.N0945 || cfg.newsMode == NewsMode.BOTH)
        && minuteOfDay >= (9 * 60 + 45 - cfg.newsPreMin)
        && minuteOfDay < (9 * 60 + 45 + cfg.newsPostMin);
    boolean n1000 = (cfg.newsMode == NewsMode.N1000 || cfg.newsMode == NewsMode.BOTH)
        && minuteOfDay >= (10 * 60 - cfg.newsPreMin)
        && minuteOfDay < (10 * 60 + cfg.newsPostMin);
    return n945 || n1000;
  }

  private boolean shouldHoldOrbForUpcomingNews(int minuteOfDay) {
    if (!cfg.holdOrbBeforeNews) return false;
    if (cfg.newsMode == NewsMode.N1000 || cfg.newsMode == NewsMode.BOTH) {
      return minuteOfDay >= cfg.rthOpenMin && minuteOfDay < (10 * 60 + cfg.newsPostMin);
    }
    if (cfg.newsMode == NewsMode.N0945) {
      return minuteOfDay >= cfg.rthOpenMin && minuteOfDay < (9 * 60 + 45 + cfg.newsPostMin);
    }
    return false;
  }

  private void evaluateGradeAndLean(State s, Out out, boolean inRth, boolean inPrimeWindow,
                                    boolean inNewsBlackout, boolean pastCutoff,
                                    boolean holdOrbPreNews, boolean orbOk) {
    if (!inRth) {
      if (out.onExhausted) {
        out.grade = Grade.B;
        out.gradeReason = "ON STRETCHED";
        out.playbookLean = "SWEEP FAVORED";
      } else {
        out.grade = Grade.A;
        out.gradeReason = "PREMARKET";
        out.playbookLean = "WAIT 09:30";
      }
      return;
    }
    if (pastCutoff) {
      out.grade = Grade.C;
      out.gradeReason = "CUTOFF";
      out.playbookLean = "NO TRADE (FLAT)";
      return;
    }
    if (inNewsBlackout) {
      out.grade = Grade.C;
      out.gradeReason = "NEWS WINDOW";
      out.playbookLean = "STAND ASIDE";
      return;
    }
    if (!s.orLocked) {
      out.grade = out.onExhausted ? Grade.B : Grade.A;
      out.gradeReason = out.onExhausted ? "ON STRETCHED" : "FORMING OR";
      out.playbookLean = holdOrbPreNews ? "HOLD FOR NEWS" : "ON SWEEP / WAIT OR";
      return;
    }

    // Both exhausted OR sloppy choppy balanced OR -> Grade C
    if (out.onExhausted && out.orWide) {
      out.grade = Grade.C;
      out.gradeReason = "EXHAUSTED";
      out.playbookLean = "NO TRADE";
      return;
    }
    if (out.orChoppy && out.vwapFlat && out.bias == Bias.NEUTRAL) {
      out.grade = Grade.C;
      out.gradeReason = "CHOPPY OR";
      out.playbookLean = "NO TRADE";
      return;
    }

    // Single caution -> Grade B (favor sweeps over ORB)
    if (out.orWide) {
      out.grade = Grade.B;
      out.gradeReason = "OR WIDE";
      out.playbookLean = "SWEEP ONLY";
    } else if (out.onExhausted) {
      out.grade = Grade.B;
      out.gradeReason = "ON STRETCHED";
      out.playbookLean = "SWEEP FAVORED";
    } else if (out.orChoppy) {
      out.grade = Grade.B;
      out.gradeReason = "OR OVERLAP";
      out.playbookLean = "SWEEP ONLY";
    } else if (holdOrbPreNews) {
      out.grade = Grade.B;
      out.gradeReason = "PRE-NEWS";
      out.playbookLean = "WAIT NEWS / SWP";
    } else if (out.vwapFlat && out.bias == Bias.NEUTRAL) {
      out.grade = Grade.B;
      out.gradeReason = "BALANCED";
      out.playbookLean = "SWEEP / WAIT BRK";
    } else {
      out.grade = Grade.A;
      out.gradeReason = out.orCompressed ? "COMPRESSED OR" : "CLEAN";
      if (orbOk) {
        if (out.bias == Bias.BULL) out.playbookLean = "ORB-L + SWEEP";
        else if (out.bias == Bias.BEAR) out.playbookLean = "ORB-S + SWEEP";
        else out.playbookLean = "ORB + SWEEP";
      } else {
        out.playbookLean = "SWEEP ONLY";
      }
    }
  }

  // -------------------------------------------------------------------------
  // Setup 1: 15m Opening Range Breakout (Break & Retest)
  // -------------------------------------------------------------------------

  private void evaluateOrb(State s, Out out, double open, double high, double low, double close,
                           double vwap, boolean inPrimeWindow, boolean inNewsBlackout,
                           boolean orbEnvironmentOk, boolean complete) {
    if (!cfg.enableOrb || !s.orLocked || !inPrimeWindow) return;

    double tk = Math.max(1e-6, cfg.tickSize);
    double atr = (!Double.isNaN(s.atr) && s.atr > 0.0) ? s.atr : Math.max(4.0 * tk, (s.orh - s.orl) * 0.25);
    double dispBuf = cfg.orbDispTicks * tk;
    double retestZone = Math.max(2.0 * tk, cfg.orbRetestZoneAtr * atr);
    double retestTol = Math.max(2.0 * tk, cfg.orbRetestTolAtr * atr);
    double barRange = high - low;
    double bodyRatio = (barRange > 0.0) ? Math.abs(close - open) / barRange : 0.0;
    double orMid = 0.5 * (s.orh + s.orl);

    // Check active wait-for-retest first
    if (s.orbPhase == ORB_WAIT_LONG) {
      int elapsed = s.barCount - s.orbBreakBar;
      boolean vwapOk = !cfg.orbRequireVwapAlign || Double.isNaN(vwap) || close >= vwap;
      if (elapsed > cfg.orbRetestWindowBars || close < orMid || (cfg.orbRequireVwapAlign && !Double.isNaN(vwap) && close < vwap - retestTol)) {
        s.orbPhase = ORB_IDLE;
      } else if (elapsed >= 1) {
        boolean touched = low <= s.orh + retestZone;
        boolean held = close >= s.orh - retestTol && vwapOk;
        double lowerWick = Math.min(open, close) - low;
        boolean rejection = (close >= open) || (barRange > 0.0 && lowerWick / barRange >= 0.35);
        if (touched && held && rejection && !inNewsBlackout && orbEnvironmentOk) {
          double stop = Math.min(low, s.orh) - cfg.sweepStopBufferTicks * tk;
          double minRisk = Math.max(4.0 * tk, 0.35 * atr);
          if (close - stop < minRisk) stop = close - minRisk;
          double target = close + cfg.orbTargetMult * (close - stop);
          if (tryEmitSignal(s, out, SetupType.ORB_LONG, SweepLevel.ORH, "ORH", close, stop, target, complete)) {
            s.orbLongFired = true;
            s.orbPhase = ORB_IDLE;
            return;
          }
        }
      }
    } else if (s.orbPhase == ORB_WAIT_SHORT) {
      int elapsed = s.barCount - s.orbBreakBar;
      boolean vwapOk = !cfg.orbRequireVwapAlign || Double.isNaN(vwap) || close <= vwap;
      if (elapsed > cfg.orbRetestWindowBars || close > orMid || (cfg.orbRequireVwapAlign && !Double.isNaN(vwap) && close > vwap + retestTol)) {
        s.orbPhase = ORB_IDLE;
      } else if (elapsed >= 1) {
        boolean touched = high >= s.orl - retestZone;
        boolean held = close <= s.orl + retestTol && vwapOk;
        double upperWick = high - Math.max(open, close);
        boolean rejection = (close <= open) || (barRange > 0.0 && upperWick / barRange >= 0.35);
        if (touched && held && rejection && !inNewsBlackout && orbEnvironmentOk) {
          double stop = Math.max(high, s.orl) + cfg.sweepStopBufferTicks * tk;
          double minRisk = Math.max(4.0 * tk, 0.35 * atr);
          if (stop - close < minRisk) stop = close + minRisk;
          double target = close - cfg.orbTargetMult * (stop - close);
          if (tryEmitSignal(s, out, SetupType.ORB_SHORT, SweepLevel.ORL, "ORL", close, stop, target, complete)) {
            s.orbShortFired = true;
            s.orbPhase = ORB_IDLE;
            return;
          }
        }
      }
    }

    // Look for clean displacement breakout if idle
    if (s.orbPhase == ORB_IDLE && orbEnvironmentOk && !inNewsBlackout) {
      boolean cleanBull = !s.orbLongFired
          && close >= s.orh + dispBuf
          && close > open
          && bodyRatio >= cfg.orbDispBodyRatio
          && (!cfg.orbRequireVwapAlign || Double.isNaN(vwap) || close > vwap);
      boolean cleanBear = !s.orbShortFired
          && close <= s.orl - dispBuf
          && close < open
          && bodyRatio >= cfg.orbDispBodyRatio
          && (!cfg.orbRequireVwapAlign || Double.isNaN(vwap) || close < vwap);

      if (cleanBull) {
        s.orbPhase = ORB_WAIT_LONG;
        s.orbBreakBar = s.barCount;
      } else if (cleanBear) {
        s.orbPhase = ORB_WAIT_SHORT;
        s.orbBreakBar = s.barCount;
      }
    }
  }

  // -------------------------------------------------------------------------
  // Setup 2: Liquidity Sweeps of ONH/ONL, 15m ORH/ORL, IBH/IBL
  // -------------------------------------------------------------------------

  private void evaluateSweeps(State s, Out out, double open, double high, double low, double close,
                              double vwap, boolean inPrimeWindow, boolean inNewsBlackout,
                              boolean complete) {
    if (!cfg.enableSweep || !inPrimeWindow) return;

    double tk = Math.max(1e-6, cfg.tickSize);
    double atr = (!Double.isNaN(s.atr) && s.atr > 0.0) ? s.atr : 10.0 * tk;
    double minPoke = cfg.sweepMinTicks * tk;
    double maxPoke = Math.max(minPoke * 2.0, cfg.sweepMaxAtr * atr);
    double retestZone = Math.max(2.0 * tk, cfg.sweepRetestZoneAtr * atr);
    double barRange = high - low;

    // Candidate triggers on this bar (deduplicated across coincident levels)
    SetupType bestDir = SetupType.NONE;
    SweepLevel bestLevel = SweepLevel.NONE;
    double bestStop = Double.NaN;
    double bestTarget = Double.NaN;
    StringBuilder combinedTags = new StringBuilder();
    int matchedMask = 0;

    for (int i = 0; i < 6; i++) {
      SweepLevel lvlType = slotToLevel(i);
      if (!isSweepSlotEnabled(s, lvlType)) continue;
      double level = slotPrice(s, lvlType);
      if (Double.isNaN(level)) continue;
      SweepSlot slot = s.sweeps[i];
      if (slot.firedToday) continue;

      boolean isHigh = lvlType.isHigh;
      boolean barOutside = isHigh ? (close > level) : (close < level);
      boolean barInside = isHigh ? (close < level) : (close > level);
      boolean poked = isHigh ? (high >= level + minPoke) : (low <= level - minPoke);
      double pokeDist = isHigh ? (high - level) : (level - low);

      boolean triggeredNow = false;

      if (slot.phase == SWP_IDLE) {
        if (poked && slot.wasInside && pokeDist <= maxPoke) {
          slot.phase = SWP_SWEPT;
          slot.extreme = isHigh ? high : low;
          slot.sweepStartBar = s.barCount;
          slot.outsideRun = barOutside ? 1 : 0;

          // Single-bar wick sweep + immediate reclaim
          boolean strongReject = isHigh
              ? (close < level && (close < open || (barRange > 0.0 && (high - close) / barRange >= 0.50)))
              : (close > level && (close > open || (barRange > 0.0 && (close - low) / barRange >= 0.50)));
          if (strongReject) {
            if (cfg.sweepEntryMode == SweepEntryMode.RECLAIM) {
              triggeredNow = true;
            } else {
              slot.phase = SWP_RECLAIMED;
              slot.reclaimBar = s.barCount;
            }
          }
        }
        slot.wasInside = barInside || !barOutside;
      } else if (slot.phase == SWP_SWEPT) {
        // Update extreme while poke is active
        if (isHigh && high > slot.extreme) slot.extreme = high;
        if (!isHigh && low < slot.extreme) slot.extreme = low;

        int elapsed = s.barCount - slot.sweepStartBar;
        double extDist = isHigh ? (slot.extreme - level) : (level - slot.extreme);

        if (barInside) {
          boolean cleanShift = isHigh
              ? (close < open || (barRange > 0.0 && (high - close) / barRange >= 0.55))
              : (close > open || (barRange > 0.0 && (close - low) / barRange >= 0.55));
          if (cleanShift) {
            if (cfg.sweepEntryMode == SweepEntryMode.RECLAIM) {
              triggeredNow = true;
            } else {
              slot.phase = SWP_RECLAIMED;
              slot.reclaimBar = s.barCount;
            }
          } else if (elapsed >= cfg.sweepMaxBars) {
            slot.phase = SWP_IDLE;
            slot.wasInside = true;
          }
        } else {
          slot.outsideRun++;
          if (elapsed >= cfg.sweepMaxBars || extDist > maxPoke) {
            // Acceptance outside level -> not a liquidity sweep
            slot.phase = SWP_IDLE;
            slot.wasInside = false;
          }
        }
      } else if (slot.phase == SWP_RECLAIMED) {
        int elapsed = s.barCount - slot.reclaimBar;
        boolean broken = isHigh ? (close > slot.extreme) : (close < slot.extreme);
        if (broken || elapsed > cfg.sweepRetestBars) {
          slot.phase = SWP_IDLE;
          slot.wasInside = barInside;
        } else if (elapsed >= 1) {
          boolean retested = isHigh
              ? (high >= level - retestZone && high <= slot.extreme + tk && close < level)
              : (low <= level + retestZone && low >= slot.extreme - tk && close > level);
          boolean confirm = isHigh
              ? (close <= open || (barRange > 0.0 && (high - close) / barRange >= 0.45))
              : (close >= open || (barRange > 0.0 && (close - low) / barRange >= 0.45));
          if (retested && confirm) {
            triggeredNow = true;
          }
        }
      }

      if (triggeredNow && !inNewsBlackout) {
        SetupType dir = isHigh ? SetupType.SWEEP_SHORT : SetupType.SWEEP_LONG;
        double stop = isHigh
            ? (slot.extreme + cfg.sweepStopBufferTicks * tk)
            : (slot.extreme - cfg.sweepStopBufferTicks * tk);
        double risk = isHigh ? (stop - close) : (close - stop);
        if (risk < 2.0 * tk) {
          risk = 2.0 * tk;
          stop = isHigh ? close + risk : close - risk;
        }
        double target = computeSweepTarget(s, lvlType, close, risk, vwap);
        double reward = isHigh ? (close - target) : (target - close);
        double rr = (risk > 0.0) ? (reward / risk) : 0.0;

        if (rr >= cfg.sweepMinRr) {
          slot.phase = SWP_IDLE;
          if (bestDir == SetupType.NONE) {
            bestDir = dir;
            bestLevel = lvlType;
            bestStop = stop;
            bestTarget = target;
            combinedTags.append(lvlType.tag);
            matchedMask |= (1 << i);
          } else if (bestDir == dir) {
            // Merge coincident swept levels (e.g. ONH+ORH) into one clean marker
            combinedTags.append('+').append(lvlType.tag);
            if (isHigh) bestStop = Math.max(bestStop, stop);
            else bestStop = Math.min(bestStop, stop);
            matchedMask |= (1 << i);
          }
        } else {
          // Poor R:R to target (e.g., already sitting on VWAP) -> reset cleanly
          slot.phase = SWP_IDLE;
          slot.wasInside = barInside;
        }
      }
    }

    if (bestDir != SetupType.NONE && out.setupType == SetupType.NONE) {
      if (tryEmitSignal(s, out, bestDir, bestLevel, combinedTags.toString(), close, bestStop, bestTarget, complete)) {
        for (int i = 0; i < 6; i++) {
          if ((matchedMask & (1 << i)) != 0) s.sweeps[i].firedToday = true;
        }
      }
    }
  }

  private double computeSweepTarget(State s, SweepLevel lvl, double entry, double risk, double vwap) {
    boolean isShort = lvl.isHigh;
    // Primary target per gameplan: VWAP (if favorable and >= 0.6R away)
    if (!Double.isNaN(vwap)) {
      double dist = isShort ? (entry - vwap) : (vwap - entry);
      if (dist >= 0.6 * risk) return vwap;
    }
    // Secondary target: opposite side of that level's range
    double opp = oppositeLevelPrice(s, lvl);
    if (!Double.isNaN(opp)) {
      double dist = isShort ? (entry - opp) : (opp - entry);
      if (dist >= 0.8 * risk) return opp;
    }
    // Fallback: 2R
    return isShort ? (entry - 2.0 * risk) : (entry + 2.0 * risk);
  }

  private boolean tryEmitSignal(State s, Out out, SetupType type, SweepLevel sweepLevel,
                                String label, double entry, double stop, double target,
                                boolean complete) {
    if (cfg.suppressOnGradeC && out.grade == Grade.C) {
      out.suppressedByGradeC = true;
      return false;
    }
    if (cfg.maxSignalsPerDay > 0 && s.daySignalCount >= cfg.maxSignalsPerDay) {
      out.suppressedByCap = true;
      return false;
    }
    if (!complete) {
      // Do not emit confirmed signal on forming bar; HUD watch status handles live anticipation
      return false;
    }
    s.daySignalCount++;
    out.setupType = type;
    out.sweepLevel = sweepLevel;
    out.levelLabel = label;
    out.entryPrice = entry;
    out.stopPrice = stop;
    out.targetPrice = target;
    double risk = Math.abs(entry - stop);
    out.rr = (risk > 0.0) ? Math.abs(target - entry) / risk : 0.0;
    return true;
  }

  private String buildWatchStatus(State s, Out out, boolean inRth, boolean inPrimeWindow,
                                  boolean inNewsBlackout, boolean pastCutoff) {
    if (out.setupType != SetupType.NONE) {
      return switch (out.setupType) {
        case ORB_LONG -> "SIGNAL: ORB-L (" + out.levelLabel + ")";
        case ORB_SHORT -> "SIGNAL: ORB-S (" + out.levelLabel + ")";
        case SWEEP_LONG -> "SIGNAL: SWP-L (" + out.levelLabel + ")";
        case SWEEP_SHORT -> "SIGNAL: SWP-S (" + out.levelLabel + ")";
        default -> "Idle";
      };
    }
    if (!inRth) return "Premarket";
    if (pastCutoff) return "Cutoff (Flat)";
    if (inNewsBlackout) return "News Blackout";
    if (out.grade == Grade.C && cfg.suppressOnGradeC) return "Stand Aside (C)";

    // Check active pending retests (actionable heads-up before entry bar closes!)
    for (int i = 0; i < 6; i++) {
      if (s.sweeps[i].phase == SWP_RECLAIMED) {
        return "WATCH: " + slotToLevel(i).tag + " Sweep Retest";
      }
    }
    if (s.orbPhase == ORB_WAIT_LONG) return "WATCH: ORH Break Retest";
    if (s.orbPhase == ORB_WAIT_SHORT) return "WATCH: ORL Break Retest";
    for (int i = 0; i < 6; i++) {
      if (s.sweeps[i].phase == SWP_SWEPT) {
        return "POKE: " + slotToLevel(i).tag + " (Wait Reclaim)";
      }
    }
    return s.orLocked ? "Scanning Levels" : "Forming 15m OR";
  }

  private boolean isSweepSlotEnabled(State s, SweepLevel lvl) {
    return switch (lvl) {
      case ONH, ONL -> cfg.sweepOn && s.hasOn;
      case ORH, ORL -> cfg.sweepOr && s.orLocked;
      case IBH, IBL -> cfg.sweepIb && s.ibLocked;
      default -> false;
    };
  }

  private static SweepLevel slotToLevel(int idx) {
    return switch (idx) {
      case 0 -> SweepLevel.ONH;
      case 1 -> SweepLevel.ONL;
      case 2 -> SweepLevel.ORH;
      case 3 -> SweepLevel.ORL;
      case 4 -> SweepLevel.IBH;
      case 5 -> SweepLevel.IBL;
      default -> SweepLevel.NONE;
    };
  }

  private static double slotPrice(State s, SweepLevel lvl) {
    return switch (lvl) {
      case ONH -> s.onh;
      case ONL -> s.onl;
      case ORH -> s.orh;
      case ORL -> s.orl;
      case IBH -> s.ibh;
      case IBL -> s.ibl;
      default -> Double.NaN;
    };
  }

  private static double oppositeLevelPrice(State s, SweepLevel lvl) {
    return switch (lvl) {
      case ONH -> s.onl;
      case ONL -> s.onh;
      case ORH -> s.orl;
      case ORL -> s.orh;
      case IBH -> s.ibl;
      case IBL -> s.ibh;
      default -> Double.NaN;
    };
  }

  private static double clamp01(double v) {
    return v < 0.0 ? 0.0 : (v > 1.0 ? 1.0 : v);
  }
}
