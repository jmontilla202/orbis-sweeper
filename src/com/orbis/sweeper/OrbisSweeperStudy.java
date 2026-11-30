package com.orbis.sweeper;

import com.motivewave.platform.sdk.common.Bar;
import com.motivewave.platform.sdk.common.BarSize;
import com.motivewave.platform.sdk.common.Coordinate;
import com.motivewave.platform.sdk.common.DataContext;
import com.motivewave.platform.sdk.common.DataSeries;
import com.motivewave.platform.sdk.common.Defaults;
import com.motivewave.platform.sdk.common.Enums$BarSizeType;
import com.motivewave.platform.sdk.common.Enums$IntervalType;
import com.motivewave.platform.sdk.common.Enums$MarkerType;
import com.motivewave.platform.sdk.common.Enums$Position;
import com.motivewave.platform.sdk.common.Enums$Size;
import com.motivewave.platform.sdk.common.Enums$ValueType;
import com.motivewave.platform.sdk.common.FontInfo;
import com.motivewave.platform.sdk.common.Instrument;
import com.motivewave.platform.sdk.common.MarkerInfo;
import com.motivewave.platform.sdk.common.NVP;
import com.motivewave.platform.sdk.common.Settings;
import com.motivewave.platform.sdk.common.desc.BooleanDescriptor;
import com.motivewave.platform.sdk.common.desc.ColorDescriptor;
import com.motivewave.platform.sdk.common.desc.DiscreteDescriptor;
import com.motivewave.platform.sdk.common.desc.DoubleDescriptor;
import com.motivewave.platform.sdk.common.desc.FontDescriptor;
import com.motivewave.platform.sdk.common.desc.IntegerDescriptor;
import com.motivewave.platform.sdk.common.desc.PathDescriptor;
import com.motivewave.platform.sdk.common.desc.SettingGroup;
import com.motivewave.platform.sdk.common.desc.SettingTab;
import com.motivewave.platform.sdk.common.desc.SettingsDescriptor;
import com.motivewave.platform.sdk.common.desc.ValueDescriptor;
import com.motivewave.platform.sdk.draw.Figure;
import com.motivewave.platform.sdk.draw.Marker;
import com.motivewave.platform.sdk.draw.Text;
import com.motivewave.platform.sdk.study.RuntimeDescriptor;
import com.motivewave.platform.sdk.study.Study;
import com.motivewave.platform.sdk.study.StudyHeader;

import java.awt.Color;
import java.awt.Font;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * MotiveWave 7.1.5 study for the 2-setup morning futures playbook:
 *  - 15m Opening Range Breakout (Break & Retest + VWAP alignment)
 *  - Liquidity Sweep (ONH/ONL, 15m ORH/ORL, IBH/IBL -> Reclaim -> Retest)
 *  - Minimal visual footprint: subtle today-only levels, compact corner HUD,
 *    and micro active stop/target guides.
 */
@StudyHeader(
    namespace = "com.orbis",
    id = "ORBIS_SWEEPER",
    name = "Orbis Sweeper",
    label = "Orbis",
    desc = "2-setup futures morning playbook: 15m ORB Break & Retest and Liquidity Sweeps "
        + "(ONH/ONL, 15m OR, IB) with premarket ADR/bias metrics and A/B/C day grading.",
    menu = "Orbis",
    overlay = true,
    signals = true,
    supportsBarUpdates = true,
    barUpdatesByDefault = true)
public class OrbisSweeperStudy extends Study {

  enum Values {
    VWAP, ONH, ONL, ORH, ORL, IBH, IBL,
    BIAS_SCORE, GRADE_NUM, ON_ADR_PCT, OR_ADR_PCT, STOP, TARGET
  }

  enum Signals {
    ORB_LONG, ORB_SHORT, SWEEP_LONG, SWEEP_SHORT
  }

  // Setting keys
  private static final String
      K_CUTOFF = "cutoffMin", K_OR_MIN = "orMin", K_IB_MIN = "ibMin",
      K_NEWS = "newsMode", K_NEWS_POST = "newsPostMin", K_HOLD_ORB_NEWS = "holdOrbNews",
      K_ADR_DAYS = "adrDays", K_ON_EXH = "onExhPct", K_OR_WIDE = "orWidePct",
      K_OR_MAX_PTS = "orMaxPts", K_SUPPRESS_C = "suppressC", K_MAX_SIGS = "maxSigs",

      K_EN_ORB = "enOrb", K_ORB_DISP_TK = "orbDispTk", K_ORB_BODY = "orbBody",
      K_ORB_RET_BARS = "orbRetBars", K_ORB_VWAP = "orbVwap", K_ORB_SKIP_CHOP = "orbSkipChop",
      K_ORB_RR = "orbRr",

      K_EN_SWP = "enSwp", K_SWP_ON = "swpOn", K_SWP_OR = "swpOr", K_SWP_IB = "swpIb",
      K_SWP_MODE = "swpMode", K_SWP_MIN_TK = "swpMinTk", K_SWP_MAX_BARS = "swpMaxBars",
      K_SWP_RET_BARS = "swpRetBars", K_SWP_STOP_TK = "swpStopTk", K_SWP_MIN_RR = "swpMinRr",

      K_TODAY_ONLY = "todayOnly", K_SHOW_ON = "showOn", K_SHOW_OR = "showOr", K_SHOW_IB = "showIb",
      K_SHOW_PRICE = "showPrice", K_SHOW_VWAP = "showVwap", K_VWAP_PATH = "vwapPath",
      K_SHOW_GUIDES = "showGuides", K_SHOW_HUD = "showHud", K_HUD_COMPACT = "hudCompact",
      K_HUD_CORNER = "hudCorner", K_HUD_OPACITY = "hudOpacity", K_FONT = "font",
      C_ON = "cOn", C_OR = "cOr", C_IB = "cIb",
      C_ORB_L = "cOrbL", C_ORB_S = "cOrbS", C_SWP_L = "cSwpL", C_SWP_S = "cSwpS",
      C_STOP = "cStop", C_TGT = "cTgt";

  private final OrbisEngine engine = new OrbisEngine(new OrbisEngine.Config());
  private final HudOverlay hud = new HudOverlay();
  private final Map<Integer, List<Figure>> signalFigsByBar = new HashMap<>();
  private final List<Figure> levelFigs = new ArrayList<>();
  private final List<Figure> activeGuideFigs = new ArrayList<>();

  // Cached display settings
  private boolean todayOnly = true, showOn = true, showOr = true, showIb = true;
  private boolean showPrice = false, showVwap = true, showGuides = true;
  private boolean showHud = true, hudCompact = false;
  private Font labelFont = new Font(Font.SANS_SERIF, Font.PLAIN, 10);
  private Font hudFont = new Font(Font.SANS_SERIF, Font.PLAIN, 11);
  private Color cOn, cOr, cIb, cOrbL, cOrbS, cSwpL, cSwpS, cStop, cTgt;

  // Latest active setup guide coordinates (only latest shown to keep chart clean)
  private long activeGuideStart = 0;
  private double activeStop = Double.NaN, activeTarget = Double.NaN;
  private long activeGuideEpochDay = Long.MIN_VALUE;

  private long seededFirstBarTime = Long.MIN_VALUE;
  private int seededAdrDays = -1;

  @Override
  public void initialize(Defaults defaults) {
    SettingsDescriptor sd = createSD();

    // ---- Tab 1: General (Session, News, Discipline) ----
    SettingTab gen = sd.addTab("General");
    SettingGroup sess = gen.addGroup("Morning Session (NY ET)");
    sess.addRow(new DiscreteDescriptor(K_CUTOFF, "Hard Stop Cutoff (ET)", "690",
        Arrays.asList(
            new NVP("11:00 AM ET", "660"),
            new NVP("11:30 AM ET", "690"),
            new NVP("12:00 PM ET", "720"),
            new NVP("16:00 PM ET (Full RTH)", "960"))));
    sess.addRow(new IntegerDescriptor(K_OR_MIN, "Opening Range (min)", 15, 5, 60, 5));
    sess.addRow(new IntegerDescriptor(K_IB_MIN, "Initial Balance (min)", 60, 30, 120, 15));

    SettingGroup news = gen.addGroup("Catalysts & Premarket Filter");
    news.addRow(new DiscreteDescriptor(K_NEWS, "Red-Folder News Today", "NONE",
        Arrays.asList(
            new NVP("None", "NONE"),
            new NVP("09:45 AM ET", "N0945"),
            new NVP("10:00 AM ET", "N1000"),
            new NVP("09:45 & 10:00 AM ET", "BOTH"))));
    news.addRow(new IntegerDescriptor(K_NEWS_POST, "News Settle Window (min)", 5, 1, 20, 1));
    news.addRow(new BooleanDescriptor(K_HOLD_ORB_NEWS, "Hold ORB Until After News", true));
    news.addRow(new IntegerDescriptor(K_ADR_DAYS, "ADR Lookback (days)", 14, 3, 30, 1));
    news.addRow(new DoubleDescriptor(K_ON_EXH, "ON Exhausted (% ADR)", 65.0, 30.0, 120.0, 5.0));
    news.addRow(new DoubleDescriptor(K_OR_WIDE, "15m OR Wide (% ADR)", 60.0, 25.0, 100.0, 5.0));
    news.addRow(new DoubleDescriptor(K_OR_MAX_PTS, "Max 15m OR Points (0=Auto)", 0.0, 0.0, 500.0, 5.0));

    SettingGroup disc = gen.addGroup("Discipline Guardrails");
    disc.addRow(new BooleanDescriptor(K_SUPPRESS_C, "Suppress Signals on Grade C", true));
    disc.addRow(new IntegerDescriptor(K_MAX_SIGS, "Max Signals/Day (0=All, 2=Cap)", 0, 0, 10, 1));

    // ---- Tab 2: Setups (ORB + Liquidity Sweeps) ----
    SettingTab setups = sd.addTab("Setups");
    SettingGroup orb = setups.addGroup("Setup 1: 15m ORB (Break & Retest)");
    orb.addRow(new BooleanDescriptor(K_EN_ORB, "Enable 15m ORB", true));
    orb.addRow(new IntegerDescriptor(K_ORB_DISP_TK, "Break Displacement (ticks)", 2, 1, 20, 1));
    orb.addRow(new DoubleDescriptor(K_ORB_BODY, "Min Break Body Ratio", 0.45, 0.10, 0.90, 0.05));
    orb.addRow(new IntegerDescriptor(K_ORB_RET_BARS, "Retest Window (bars)", 12, 2, 40, 1));
    orb.addRow(new BooleanDescriptor(K_ORB_VWAP, "Require VWAP Alignment", true));
    orb.addRow(new BooleanDescriptor(K_ORB_SKIP_CHOP, "Skip Choppy/Overlapping OR", true));
    orb.addRow(new DoubleDescriptor(K_ORB_RR, "ORB Target R-Multiple", 2.0, 1.0, 5.0, 0.25));

    SettingGroup swp = setups.addGroup("Setup 2: Liquidity Sweeps");
    swp.addRow(new BooleanDescriptor(K_EN_SWP, "Enable Liquidity Sweeps", true));
    swp.addRow(new BooleanDescriptor(K_SWP_ON, "Watch Overnight High/Low (ONH/ONL)", true));
    swp.addRow(new BooleanDescriptor(K_SWP_OR, "Watch 15m OR High/Low (ORH/ORL)", true));
    swp.addRow(new BooleanDescriptor(K_SWP_IB, "Watch Initial Balance (IBH/IBL)", true));
    swp.addRow(new DiscreteDescriptor(K_SWP_MODE, "Sweep Entry Trigger", "RETEST",
        Arrays.asList(
            new NVP("Retest After Reclaim (Playbook)", "RETEST"),
            new NVP("Immediate Reclaim Close", "RECLAIM"))));
    swp.addRow(new IntegerDescriptor(K_SWP_MIN_TK, "Min Sweep Poke (ticks)", 2, 1, 20, 1));
    swp.addRow(new IntegerDescriptor(K_SWP_MAX_BARS, "Max Bars to Reclaim", 3, 1, 8, 1));
    swp.addRow(new IntegerDescriptor(K_SWP_RET_BARS, "Retest Window (bars)", 6, 1, 20, 1));
    swp.addRow(new IntegerDescriptor(K_SWP_STOP_TK, "Stop Buffer Beyond Wick (ticks)", 2, 1, 20, 1));
    swp.addRow(new DoubleDescriptor(K_SWP_MIN_RR, "Min Target R:R (0=Off)", 1.0, 0.0, 4.0, 0.25));

    // ---- Tab 3: Display (Minimal, Clutter-Free) ----
    SettingTab disp = sd.addTab("Display");
    SettingGroup levels = disp.addGroup("Key Levels (Minimal)");
    levels.addRow(new BooleanDescriptor(K_TODAY_ONLY, "Show Today's Levels Only", true));
    levels.addRow(new BooleanDescriptor(K_SHOW_ON, "Show ONH / ONL", true));
    levels.addRow(new BooleanDescriptor(K_SHOW_OR, "Show 15m ORH / ORL", true));
    levels.addRow(new BooleanDescriptor(K_SHOW_IB, "Show IBH / IBL", true));
    levels.addRow(new BooleanDescriptor(K_SHOW_PRICE, "Show Price in Level Tags", false));
    levels.addRow(new BooleanDescriptor(K_SHOW_VWAP, "Show RTH VWAP", true));
    levels.addRow(new PathDescriptor(K_VWAP_PATH, "VWAP Line",
        new Color(234, 179, 8, 175), 1.25f, null, true, false, true));
    levels.addRow(new BooleanDescriptor(K_SHOW_GUIDES, "Show Latest Stop/Target Guide", true));

    SettingGroup hudGrp = disp.addGroup("Corner HUD");
    hudGrp.addRow(new BooleanDescriptor(K_SHOW_HUD, "Show Premarket/Bias HUD", true));
    hudGrp.addRow(new BooleanDescriptor(K_HUD_COMPACT, "Compact 3-Line HUD", false));
    hudGrp.addRow(new DiscreteDescriptor(K_HUD_CORNER, "HUD Corner", "TOP_RIGHT",
        Arrays.asList(
            new NVP("Top Right", "TOP_RIGHT"),
            new NVP("Top Left", "TOP_LEFT"),
            new NVP("Bottom Right", "BOTTOM_RIGHT"),
            new NVP("Bottom Left", "BOTTOM_LEFT"))));
    hudGrp.addRow(new IntegerDescriptor(K_HUD_OPACITY, "HUD Opacity (40-255)", 205, 40, 255, 10));
    hudGrp.addRow(new FontDescriptor(K_FONT, "HUD / Tag Font", new Font(Font.SANS_SERIF, Font.PLAIN, 11)));

    SettingGroup cols = disp.addGroup("Colors (Subtle Defaults)");
    cols.addRow(new ColorDescriptor(C_ON, "ONH / ONL", new Color(148, 163, 184, 170)));
    cols.addRow(new ColorDescriptor(C_OR, "15m ORH / ORL", new Color(56, 189, 248, 185)));
    cols.addRow(new ColorDescriptor(C_IB, "IBH / IBL", new Color(167, 139, 250, 170)));
    cols.addRow(new ColorDescriptor(C_ORB_L, "ORB Long", new Color(34, 197, 94)));
    cols.addRow(new ColorDescriptor(C_ORB_S, "ORB Short", new Color(239, 68, 68)));
    cols.addRow(new ColorDescriptor(C_SWP_L, "Sweep Long", new Color(56, 189, 248)));
    cols.addRow(new ColorDescriptor(C_SWP_S, "Sweep Short", new Color(245, 158, 11)));
    cols.addRow(new ColorDescriptor(C_STOP, "Stop Guide", new Color(239, 68, 68, 185)));
    cols.addRow(new ColorDescriptor(C_TGT, "Target Guide", new Color(34, 197, 94, 185)));

    // ---- Runtime Descriptor ----
    RuntimeDescriptor rd = createRD();
    rd.setLabelPrefix("Orbis");
    rd.declarePath(Values.VWAP, K_VWAP_PATH);

    rd.exportValue(new ValueDescriptor(Values.VWAP, "RTH VWAP", new String[]{}));
    rd.exportValue(new ValueDescriptor(Values.ONH, "ONH", new String[]{}));
    rd.exportValue(new ValueDescriptor(Values.ONL, "ONL", new String[]{}));
    rd.exportValue(new ValueDescriptor(Values.ORH, "15m ORH", new String[]{}));
    rd.exportValue(new ValueDescriptor(Values.ORL, "15m ORL", new String[]{}));
    rd.exportValue(new ValueDescriptor(Values.IBH, "IBH", new String[]{}));
    rd.exportValue(new ValueDescriptor(Values.IBL, "IBL", new String[]{}));
    rd.exportValue(new ValueDescriptor(Values.BIAS_SCORE, Enums$ValueType.INTEGER, "Bias Score", new String[]{}));
    rd.exportValue(new ValueDescriptor(Values.GRADE_NUM, Enums$ValueType.INTEGER, "Grade (3=A,2=B,1=C)", new String[]{}));
    rd.exportValue(new ValueDescriptor(Values.ON_ADR_PCT, "ON % ADR", new String[]{}));
    rd.exportValue(new ValueDescriptor(Values.OR_ADR_PCT, "OR % ADR", new String[]{}));
    rd.exportValue(new ValueDescriptor(Values.STOP, "Setup Stop", new String[]{}));
    rd.exportValue(new ValueDescriptor(Values.TARGET, "Setup Target", new String[]{}));

    rd.declareSignal(Signals.ORB_LONG, "15m ORB Long (Break & Retest)");
    rd.declareSignal(Signals.ORB_SHORT, "15m ORB Short (Break & Retest)");
    rd.declareSignal(Signals.SWEEP_LONG, "Liquidity Sweep Long");
    rd.declareSignal(Signals.SWEEP_SHORT, "Liquidity Sweep Short");
  }

  @Override
  public int getMinBars() {
    return 30;
  }

  @Override
  public void onSettingsUpdated(DataContext ctx) {
    engine.reset();
    seededFirstBarTime = Long.MIN_VALUE;
  }

  @Override
  protected void precalculate(DataContext ctx) {
    Settings st = getSettings();
    if (st == null) return;
    readSettings(st, ctx.getInstrument());
    maybeSeedDailyHistory(ctx);
  }

  @Override
  protected void calculate(int index, DataContext ctx) {
    DataSeries series = ctx.getDataSeries();
    if (series == null || index < 0 || index >= series.size()) return;

    if (index == 0 || index != engine.lastCommittedIndex() + 1) {
      // Full resync
      clearFigures();
      signalFigsByBar.clear();
      levelFigs.clear();
      activeGuideFigs.clear();
      activeGuideStart = 0;
      activeStop = Double.NaN;
      activeTarget = Double.NaN;
      activeGuideEpochDay = Long.MIN_VALUE;
      addFigure(hud);
      engine.reset();
      for (int k = 0; k < index; k++) {
        feed(k, series, ctx, true);
      }
    }

    boolean complete = series.isComplete(index);
    feed(index, series, ctx, complete);
  }

  private void feed(int k, DataSeries series, DataContext ctx, boolean complete) {
    long time = series.getStartTime(k);
    double o = series.getOpen(k);
    double h = series.getHigh(k);
    double l = series.getLow(k);
    double c = series.getClose(k);
    double vol = series.getVolumeAsFloat(k);

    OrbisEngine.Out out = engine.process(k, time, o, h, l, c, vol, complete);

    // ---- Exported series & VWAP path ----
    series.setDouble(k, Values.VWAP, (showVwap && out.inRth && !Double.isNaN(out.vwap)) ? out.vwap : null);
    series.setDouble(k, Values.ONH, Double.isNaN(out.onh) ? null : out.onh);
    series.setDouble(k, Values.ONL, Double.isNaN(out.onl) ? null : out.onl);
    series.setDouble(k, Values.ORH, Double.isNaN(out.orh) ? null : out.orh);
    series.setDouble(k, Values.ORL, Double.isNaN(out.orl) ? null : out.orl);
    series.setDouble(k, Values.IBH, Double.isNaN(out.ibh) ? null : out.ibh);
    series.setDouble(k, Values.IBL, Double.isNaN(out.ibl) ? null : out.ibl);
    series.setInt(k, Values.BIAS_SCORE, out.biasScore);
    series.setInt(k, Values.GRADE_NUM, out.grade == OrbisEngine.Grade.A ? 3 : (out.grade == OrbisEngine.Grade.B ? 2 : 1));
    series.setDouble(k, Values.ON_ADR_PCT, Double.isNaN(out.onAdrPct) ? null : out.onAdrPct * 100.0);
    series.setDouble(k, Values.OR_ADR_PCT, Double.isNaN(out.orAdrPct) ? null : out.orAdrPct * 100.0);
    series.setDouble(k, Values.STOP, Double.isNaN(out.stopPrice) ? null : out.stopPrice);
    series.setDouble(k, Values.TARGET, Double.isNaN(out.targetPrice) ? null : out.targetPrice);

    // Clear active stop/target guide when rolling into a new trading day
    if (complete && out.tradingDayEpochDay != activeGuideEpochDay && activeGuideEpochDay != Long.MIN_VALUE) {
      activeStop = Double.NaN;
      activeTarget = Double.NaN;
      activeGuideStart = 0;
    }

    // ---- Signals & per-bar markers (confirmed bars only) ----
    List<Figure> oldBarFigs = signalFigsByBar.remove(k);
    if (oldBarFigs != null) {
      for (Figure f : oldBarFigs) removeFigure(f);
    }

    if (complete && out.setupType != OrbisEngine.SetupType.NONE) {
      emitSignalAndMarker(k, time, h, l, out, ctx);
      activeGuideStart = time;
      activeStop = out.stopPrice;
      activeTarget = out.targetPrice;
      activeGuideEpochDay = out.tradingDayEpochDay;
    }

    // ---- Rebuild minimal level lines, latest guide, and HUD on latest bar ----
    if (k == series.size() - 1) {
      hud.update(out, engine.config());
      rebuildLevelFigures(series, ctx.getInstrument());
      rebuildActiveGuides(series, ctx.getInstrument());
    }
  }

  private void emitSignalAndMarker(int k, long time, double h, double l,
                                   OrbisEngine.Out out, DataContext ctx) {
    boolean isLong = (out.setupType == OrbisEngine.SetupType.ORB_LONG
        || out.setupType == OrbisEngine.SetupType.SWEEP_LONG);
    boolean isOrb = (out.setupType == OrbisEngine.SetupType.ORB_LONG
        || out.setupType == OrbisEngine.SetupType.ORB_SHORT);

    Color col = isOrb ? (isLong ? cOrbL : cOrbS) : (isLong ? cSwpL : cSwpS);
    String txt = isOrb ? "ORB" : ("SWP " + out.levelLabel);

    Signals sigKey = switch (out.setupType) {
      case ORB_LONG -> Signals.ORB_LONG;
      case ORB_SHORT -> Signals.ORB_SHORT;
      case SWEEP_LONG -> Signals.SWEEP_LONG;
      case SWEEP_SHORT -> Signals.SWEEP_SHORT;
      default -> null;
    };
    if (sigKey != null) {
      Instrument ins = ctx.getInstrument();
      String msg = txt + " @ " + fmt(ins, out.entryPrice)
          + " | SL " + fmt(ins, out.stopPrice)
          + " | TP " + fmt(ins, out.targetPrice)
          + " | Grade " + out.grade;
      ctx.signal(k, sigKey, msg, isLong ? 1 : -1);
    }

    MarkerInfo mi = new MarkerInfo(Enums$MarkerType.TRIANGLE, Enums$Size.SMALL, col, col, true);
    Marker m = new Marker(new Coordinate(time, isLong ? l : h),
        isLong ? Enums$Position.BOTTOM : Enums$Position.TOP, mi, txt);
    m.setTextValue(txt);
    styleMarkerText(m.getText(), col);

    List<Figure> barFigs = new ArrayList<>(1);
    barFigs.add(m);
    signalFigsByBar.put(k, barFigs);
    addFigure(m);
  }

  private void styleMarkerText(Text t, Color col) {
    if (t == null) return;
    t.setFont(labelFont);
    t.setTextColor(col);
    t.setShowBorder(false);
    t.setShowOutline(false);
    t.setBackground(null);
    t.setBGColor1(null);
    t.setBGColor2(null);
  }

  private void rebuildLevelFigures(DataSeries series, Instrument ins) {
    for (Figure f : levelFigs) removeFigure(f);
    levelFigs.clear();

    List<OrbisEngine.SessionLevels> sessions = todayOnly
        ? singletonOrEmpty(engine.currentSessionLevels())
        : engine.allSessionLevels();
    if (sessions.isEmpty()) return;

    double tk = (ins != null && ins.getTickSize() > 0) ? ins.getTickSize() : 0.25;
    long lastChartTime = series.getStartTime(series.size() - 1);
    int lastIdx = sessions.size() - 1;

    for (int sIdx = 0; sIdx < sessions.size(); sIdx++) {
      OrbisEngine.SessionLevels sl = sessions.get(sIdx);
      boolean isCurrent = (sIdx == lastIdx);
      long endT = isCurrent ? lastChartTime : sl.lastBarTime;

      // Collect candidate lines for this session and merge coincident prices (<= 1 tick apart)
      List<RawLevel> raw = new ArrayList<>(6);
      if (showOn && sl.hasOn) {
        long startT = sl.rthStartTime > 0 ? sl.rthStartTime : sl.onStartTime;
        raw.add(new RawLevel(startT, endT, sl.onh, "ONH", cOn, new float[]{2f, 4f}));
        raw.add(new RawLevel(startT, endT, sl.onl, "ONL", cOn, new float[]{2f, 4f}));
      }
      if (showOr && !Double.isNaN(sl.orh) && !Double.isNaN(sl.orl)) {
        long startT = sl.orLockTime > 0 ? sl.orLockTime : sl.orStartTime;
        raw.add(new RawLevel(startT, endT, sl.orh, "ORH", cOr, new float[]{5f, 4f}));
        raw.add(new RawLevel(startT, endT, sl.orl, "ORL", cOr, new float[]{5f, 4f}));
      }
      if (showIb && sl.ibLocked && !Double.isNaN(sl.ibh) && !Double.isNaN(sl.ibl)) {
        long startT = sl.ibLockTime > 0 ? sl.ibLockTime : sl.ibStartTime;
        raw.add(new RawLevel(startT, endT, sl.ibh, "IBH", cIb, new float[]{6f, 4f, 2f, 4f}));
        raw.add(new RawLevel(startT, endT, sl.ibl, "IBL", cIb, new float[]{6f, 4f, 2f, 4f}));
      }

      boolean[] merged = new boolean[raw.size()];
      for (int i = 0; i < raw.size(); i++) {
        if (merged[i]) continue;
        RawLevel base = raw.get(i);
        if (Double.isNaN(base.price) || base.startTime <= 0) continue;

        StringBuilder tag = new StringBuilder(base.tag);
        long minStart = base.startTime;
        Color col = base.color;
        float[] dash = base.dash;

        for (int j = i + 1; j < raw.size(); j++) {
          if (merged[j]) continue;
          RawLevel other = raw.get(j);
          if (!Double.isNaN(other.price) && Math.abs(other.price - base.price) <= tk * 1.01) {
            merged[j] = true;
            tag.append('/').append(other.tag);
            if (other.startTime > 0 && other.startTime < minStart) minStart = other.startTime;
            // Prefer OR or IB tint when merged with ON
            col = other.color;
            dash = other.dash;
          }
        }
        if (showPrice) {
          tag.append(' ').append(fmt(ins, base.price));
        }
        LevelLineFigure lf = new LevelLineFigure(minStart, base.endTime, base.price,
            tag.toString(), col, 1.0f, dash, labelFont, isCurrent);
        levelFigs.add(lf);
        addFigure(lf);
      }
    }
  }

  private void rebuildActiveGuides(DataSeries series, Instrument ins) {
    for (Figure f : activeGuideFigs) removeFigure(f);
    activeGuideFigs.clear();
    if (!showGuides || activeGuideStart <= 0) return;

    long lastTime = series.getStartTime(series.size() - 1);
    long barMs = Math.max(60_000L, series.getBarSize().getSizeMillis());
    long endTime = Math.max(lastTime, activeGuideStart + 8L * barMs);

    if (!Double.isNaN(activeStop)) {
      String lbl = showPrice ? ("SL " + fmt(ins, activeStop)) : "SL";
      LevelLineFigure f = new LevelLineFigure(activeGuideStart, endTime, activeStop, lbl,
          cStop, 1.0f, new float[]{3f, 3f}, labelFont, false);
      activeGuideFigs.add(f);
      addFigure(f);
    }
    if (!Double.isNaN(activeTarget)) {
      String lbl = showPrice ? ("TP " + fmt(ins, activeTarget)) : "TP";
      LevelLineFigure f = new LevelLineFigure(activeGuideStart, endTime, activeTarget, lbl,
          cTgt, 1.0f, new float[]{3f, 3f}, labelFont, false);
      activeGuideFigs.add(f);
      addFigure(f);
    }
  }

  private void maybeSeedDailyHistory(DataContext ctx) {
    DataSeries series = ctx.getDataSeries();
    Instrument ins = ctx.getInstrument();
    if (series == null || ins == null || series.size() == 0) return;

    long firstBarTime = series.getStartTime(0);
    int adrDays = engine.config().adrLookbackDays;
    if (firstBarTime == seededFirstBarTime && adrDays == seededAdrDays) return;
    seededFirstBarTime = firstBarTime;
    seededAdrDays = adrDays;

    try {
      LocalDate firstTradeDate = toTradeDate(firstBarTime, engine.config().globexOpenMin);
      long lookbackMs = (long) (adrDays + 15) * 86_400_000L;
      BarSize daily = BarSize.getBarSize(Enums$BarSizeType.LINEAR, Enums$IntervalType.DAY, 1);
      @SuppressWarnings("unchecked")
      List<Bar> bars = ins.getBars(firstBarTime - lookbackMs, firstBarTime, daily, true);
      if (bars == null || bars.isEmpty()) return;

      List<Double> priorRanges = new ArrayList<>(adrDays + 4);
      double pdh = Double.NaN, pdl = Double.NaN, pdc = Double.NaN;
      for (Bar b : bars) {
        if (b == null) continue;
        LocalDate d = Instant.ofEpochMilli(b.getStartTime()).atZone(OrbisEngine.NY_ZONE).toLocalDate();
        if (!d.isBefore(firstTradeDate)) continue;
        double range = b.getHigh() - b.getLow();
        if (range > 0.0) {
          priorRanges.add(range);
          pdh = b.getHigh();
          pdl = b.getLow();
          pdc = b.getClose();
        }
      }
      if (!priorRanges.isEmpty()) {
        int start = Math.max(0, priorRanges.size() - adrDays);
        double[] arr = new double[priorRanges.size() - start];
        for (int i = start; i < priorRanges.size(); i++) arr[i - start] = priorRanges.get(i);
        engine.setDailySeed(arr, pdh, pdl, pdc);
      }
    } catch (Throwable ignored) {
      // Fallback: ADR builds automatically from intraday RTH sessions on chart
    }
  }

  private void readSettings(Settings st, Instrument ins) {
    OrbisEngine.Config c = new OrbisEngine.Config();
    c.tickSize = (ins != null && ins.getTickSize() > 0) ? ins.getTickSize() : 0.25;
    c.windowEndMin = parseIntSafe(st.getString(K_CUTOFF, "690"), 690);
    c.orMinutes = st.getInteger(K_OR_MIN, 15);
    c.ibMinutes = st.getInteger(K_IB_MIN, 60);
    c.newsMode = parseEnum(OrbisEngine.NewsMode.class, st.getString(K_NEWS, "NONE"), OrbisEngine.NewsMode.NONE);
    c.newsPostMin = st.getInteger(K_NEWS_POST, 5);
    c.holdOrbBeforeNews = st.getBoolean(K_HOLD_ORB_NEWS, true);
    c.adrLookbackDays = st.getInteger(K_ADR_DAYS, 14);
    c.onExhaustedPct = st.getDouble(K_ON_EXH, 65.0) / 100.0;
    c.orWidePct = st.getDouble(K_OR_WIDE, 60.0) / 100.0;
    c.orMaxPoints = st.getDouble(K_OR_MAX_PTS, 0.0);
    c.suppressOnGradeC = st.getBoolean(K_SUPPRESS_C, true);
    c.maxSignalsPerDay = st.getInteger(K_MAX_SIGS, 0);

    c.enableOrb = st.getBoolean(K_EN_ORB, true);
    c.orbDispTicks = st.getInteger(K_ORB_DISP_TK, 2);
    c.orbDispBodyRatio = st.getDouble(K_ORB_BODY, 0.45);
    c.orbRetestWindowBars = st.getInteger(K_ORB_RET_BARS, 12);
    c.orbRequireVwapAlign = st.getBoolean(K_ORB_VWAP, true);
    c.skipOrbOnChop = st.getBoolean(K_ORB_SKIP_CHOP, true);
    c.orbTargetMult = st.getDouble(K_ORB_RR, 2.0);

    c.enableSweep = st.getBoolean(K_EN_SWP, true);
    c.sweepOn = st.getBoolean(K_SWP_ON, true);
    c.sweepOr = st.getBoolean(K_SWP_OR, true);
    c.sweepIb = st.getBoolean(K_SWP_IB, true);
    c.sweepEntryMode = parseEnum(OrbisEngine.SweepEntryMode.class, st.getString(K_SWP_MODE, "RETEST"), OrbisEngine.SweepEntryMode.RETEST);
    c.sweepMinTicks = st.getInteger(K_SWP_MIN_TK, 2);
    c.sweepMaxBars = st.getInteger(K_SWP_MAX_BARS, 3);
    c.sweepRetestBars = st.getInteger(K_SWP_RET_BARS, 6);
    c.sweepStopBufferTicks = st.getInteger(K_SWP_STOP_TK, 2);
    c.sweepMinRr = st.getDouble(K_SWP_MIN_RR, 1.0);
    engine.setConfig(c);

    todayOnly = st.getBoolean(K_TODAY_ONLY, true);
    showOn = st.getBoolean(K_SHOW_ON, true);
    showOr = st.getBoolean(K_SHOW_OR, true);
    showIb = st.getBoolean(K_SHOW_IB, true);
    showPrice = st.getBoolean(K_SHOW_PRICE, false);
    showVwap = st.getBoolean(K_SHOW_VWAP, true);
    showGuides = st.getBoolean(K_SHOW_GUIDES, true);
    showHud = st.getBoolean(K_SHOW_HUD, true);
    hudCompact = st.getBoolean(K_HUD_COMPACT, false);

    FontInfo fi = st.getFont(K_FONT);
    hudFont = (fi != null && fi.getFont() != null) ? fi.getFont() : new Font(Font.SANS_SERIF, Font.PLAIN, 11);
    labelFont = hudFont.deriveFont(Font.PLAIN, Math.max(9f, hudFont.getSize2D() - 1f));

    hud.setVisible(showHud);
    hud.setCompact(hudCompact);
    hud.setCorner(parseEnum(Enums$Position.class, st.getString(K_HUD_CORNER, "TOP_RIGHT"), Enums$Position.TOP_RIGHT));
    hud.setOpacity(st.getInteger(K_HUD_OPACITY, 205));
    hud.setFont(hudFont);

    cOn = colorOr(st.getColor(C_ON), new Color(148, 163, 184, 170));
    cOr = colorOr(st.getColor(C_OR), new Color(56, 189, 248, 185));
    cIb = colorOr(st.getColor(C_IB), new Color(167, 139, 250, 170));
    cOrbL = colorOr(st.getColor(C_ORB_L), new Color(34, 197, 94));
    cOrbS = colorOr(st.getColor(C_ORB_S), new Color(239, 68, 68));
    cSwpL = colorOr(st.getColor(C_SWP_L), new Color(56, 189, 248));
    cSwpS = colorOr(st.getColor(C_SWP_S), new Color(245, 158, 11));
    cStop = colorOr(st.getColor(C_STOP), new Color(239, 68, 68, 185));
    cTgt = colorOr(st.getColor(C_TGT), new Color(34, 197, 94, 185));
  }

  private static LocalDate toTradeDate(long timeMs, int globexOpenMin) {
    ZonedDateTime ny = Instant.ofEpochMilli(timeMs).atZone(OrbisEngine.NY_ZONE);
    int min = ny.getHour() * 60 + ny.getMinute();
    return (min >= globexOpenMin) ? ny.toLocalDate().plusDays(1) : ny.toLocalDate();
  }

  private static List<OrbisEngine.SessionLevels> singletonOrEmpty(OrbisEngine.SessionLevels sl) {
    List<OrbisEngine.SessionLevels> list = new ArrayList<>(1);
    if (sl != null) list.add(sl);
    return list;
  }

  private static Color colorOr(Color c, Color def) {
    return c != null ? c : def;
  }

  private static String fmt(Instrument ins, double price) {
    if (Double.isNaN(price)) return "n/a";
    return ins != null ? ins.format(price) : String.format("%.2f", price);
  }

  private static int parseIntSafe(String s, int def) {
    if (s == null) return def;
    try { return Integer.parseInt(s.trim()); } catch (NumberFormatException e) { return def; }
  }

  private static <E extends Enum<E>> E parseEnum(Class<E> cls, String s, E def) {
    if (s == null) return def;
    try { return Enum.valueOf(cls, s.trim()); } catch (IllegalArgumentException e) { return def; }
  }

  private static final class RawLevel {
    final long startTime, endTime;
    final double price;
    final String tag;
    final Color color;
    final float[] dash;

    RawLevel(long startTime, long endTime, double price, String tag, Color color, float[] dash) {
      this.startTime = startTime;
      this.endTime = endTime;
      this.price = price;
      this.tag = tag;
      this.color = color;
      this.dash = dash;
    }
  }
}
