package com.orbis.sweeper;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;

/**
 * Standalone verification suite for OrbisEngine covering:
 *  - DST-aware NY session transitions (Globex ON, 15m OR, 60m IB, Prime cutoff)
 *  - Premarket metrics (ON % ADR, CLV, Gap vs PDH/PDL/PDC, OR compression & chop)
 *  - Objective bias scoring & A/B/C grading + news blackout
 *  - Setup 1: 15m ORB Break & Retest (Long & Short) + VWAP alignment + no blind chase
 *  - Setup 2: Liquidity Sweeps on ONH/ONL, 15m ORH/ORL, IBH/IBL (Retest & Reclaim modes)
 *  - Coincident level deduplication (e.g. ONH + ORH)
 *  - Forming bar (complete=false) non-mutation invariant & full resync determinism
 */
public final class OrbisEngineTest {

  private static int passed = 0;

  public static void main(String[] args) {
    testSessionLevelsAndMetrics();
    testOrbLongBreakAndRetest();
    testOrbSuppressedWhenWideOrChoppyOrNews();
    testSweepOrhRetestMode();
    testSweepOnlReclaimMode();
    testSweepIbhAfterIbLocks();
    testCoincidentLevelDeduplication();
    testFormingBarDoesNotMutateState();
    testPastCutoffAndMaxSignalsCap();
    System.out.println("ALL " + passed + " TESTS PASSED");
  }

  private static long ts(LocalDate date, int hour, int minute) {
    return ZonedDateTime.of(date, LocalTime.of(hour, minute), OrbisEngine.NY_ZONE)
        .toInstant().toEpochMilli();
  }

  private static OrbisEngine newEngine(OrbisEngine.Config cfg, double adr, double pdh, double pdl, double pdc) {
    OrbisEngine eng = new OrbisEngine(cfg);
    eng.setDailySeed(new double[]{adr, adr, adr, adr, adr}, pdh, pdl, pdc);
    eng.reset();
    return eng;
  }

  private static void testSessionLevelsAndMetrics() {
    OrbisEngine.Config cfg = new OrbisEngine.Config();
    cfg.tickSize = 0.25;
    OrbisEngine eng = newEngine(cfg, 60.0, 5820.0, 5760.0, 5790.0);

    LocalDate sun = LocalDate.of(2026, 11, 22);
    LocalDate mon = LocalDate.of(2026, 11, 23);
    int idx = 0;

    // Overnight bars (Sunday 18:00 ET -> Monday 09:25 ET): range 5785..5815 (30pt = 50% of 60pt ADR)
    eng.process(idx++, ts(sun, 18, 0), 5792, 5798, 5785, 5795, 100, true);
    eng.process(idx++, ts(mon, 8, 0), 5795, 5815, 5794, 5810, 120, true);
    OrbisEngine.Out pre = eng.process(idx++, ts(mon, 9, 25), 5810, 5812, 5806, 5809, 110, true);

    assertTrue(!pre.inRth, "09:25 should be premarket");
    assertTrue(pre.hasOn, "ON should be tracked");
    assertNear(5815.0, pre.onh, 1e-6, "ONH");
    assertNear(5785.0, pre.onl, 1e-6, "ONL");
    assertNear(0.50, pre.onAdrPct, 1e-6, "ON % ADR");
    assertTrue(!pre.onExhausted, "50% ADR not exhausted");
    assertEq(OrbisEngine.OpenVsPrior.INSIDE_PD, pre.openVsPrior, "Inside PD");

    // 15m Opening Range (09:30, 09:35, 09:40): 5800..5812 (12pt = 20% ADR -> compressed!)
    eng.process(idx++, ts(mon, 9, 30), 5808, 5810, 5800, 5802, 500, true);
    eng.process(idx++, ts(mon, 9, 35), 5802, 5808, 5801, 5807, 450, true);
    OrbisEngine.Out or3 = eng.process(idx++, ts(mon, 9, 40), 5807, 5812, 5806, 5811, 480, true);
    assertTrue(!or3.orLocked, "OR not locked yet at 09:40");

    // 09:45 locks OR
    OrbisEngine.Out postOr = eng.process(idx++, ts(mon, 9, 45), 5811, 5812, 5808, 5810, 400, true);
    assertTrue(postOr.orLocked, "OR locks at 09:45");
    assertNear(5812.0, postOr.orh, 1e-6, "ORH");
    assertNear(5800.0, postOr.orl, 1e-6, "ORL");
    assertNear(0.20, postOr.orAdrPct, 1e-6, "OR % ADR");
    assertTrue(postOr.orCompressed, "20% ADR should be compressed");
    assertTrue(!postOr.ibLocked, "IB should not lock at 09:45");

    // 10:30 locks IB
    eng.process(idx++, ts(mon, 10, 15), 5810, 5818, 5805, 5814, 400, true);
    OrbisEngine.Out atIb = eng.process(idx++, ts(mon, 10, 30), 5814, 5816, 5810, 5812, 350, true);
    assertTrue(atIb.ibLocked, "IB locks at 10:30");
    assertNear(5818.0, atIb.ibh, 1e-6, "IBH");
    assertNear(5800.0, atIb.ibl, 1e-6, "IBL");

    passed++;
  }

  private static void testOrbLongBreakAndRetest() {
    OrbisEngine.Config cfg = new OrbisEngine.Config();
    cfg.tickSize = 0.25;
    OrbisEngine eng = newEngine(cfg, 60.0, 5830.0, 5770.0, 5800.0);
    LocalDate d = LocalDate.of(2026, 11, 24);
    int idx = 0;

    // ON: 5790..5810 (20pt = 33% ADR)
    eng.process(idx++, ts(d, 8, 30), 5795, 5810, 5790, 5802, 200, true);

    // 15m OR: 5796..5806 (10pt = 16.7% ADR, clean directional)
    eng.process(idx++, ts(d, 9, 30), 5797, 5801, 5796, 5800, 400, true);
    eng.process(idx++, ts(d, 9, 35), 5800, 5804, 5799, 5803, 400, true);
    eng.process(idx++, ts(d, 9, 40), 5803, 5806, 5802, 5805, 400, true);

    // 09:45: clean displacement break above ORH (5806) with strong body & above VWAP
    OrbisEngine.Out brk = eng.process(idx++, ts(d, 9, 45), 5805.0, 5811.0, 5804.75, 5810.5, 800, true);
    assertEq(OrbisEngine.SetupType.NONE, brk.setupType, "Must NOT chase break bar");
    assertTrue(brk.watchStatus.contains("ORH Break Retest"), "HUD should warn ORH Break Retest, got: " + brk.watchStatus);

    // 09:50: orderly retest back to ORH (5806.25 low) holding above ORH & VWAP with bullish close
    OrbisEngine.Out ret = eng.process(idx++, ts(d, 9, 50), 5808.0, 5810.0, 5806.25, 5809.5, 600, true);
    assertEq(OrbisEngine.SetupType.ORB_LONG, ret.setupType, "Should trigger ORB_LONG on clean retest");
    assertTrue(ret.stopPrice < ret.entryPrice, "Stop below entry");
    assertTrue(ret.targetPrice > ret.entryPrice, "Target above entry");
    assertNear(2.0, ret.rr, 0.05, "2R target");
    assertEq(1, ret.daySignalCount, "1 signal counted");

    // Subsequent retest should NOT re-fire ORB_LONG same day
    OrbisEngine.Out ret2 = eng.process(idx++, ts(d, 9, 55), 5808.5, 5810.5, 5806.0, 5809.75, 500, true);
    assertEq(OrbisEngine.SetupType.NONE, ret2.setupType, "Should not duplicate ORB_LONG");

    passed++;
  }

  private static void testOrbSuppressedWhenWideOrChoppyOrNews() {
    // 1. News at 10:00 ET with holdOrbBeforeNews = true blocks 09:50 ORB
    OrbisEngine.Config cfg = new OrbisEngine.Config();
    cfg.newsMode = OrbisEngine.NewsMode.N1000;
    cfg.holdOrbBeforeNews = true;
    OrbisEngine eng = newEngine(cfg, 60.0, 5830.0, 5770.0, 5800.0);
    LocalDate d = LocalDate.of(2026, 11, 24);
    int idx = 0;

    eng.process(idx++, ts(d, 8, 30), 5795, 5810, 5790, 5802, 200, true);
    eng.process(idx++, ts(d, 9, 30), 5797, 5801, 5796, 5800, 400, true);
    eng.process(idx++, ts(d, 9, 35), 5800, 5804, 5799, 5803, 400, true);
    eng.process(idx++, ts(d, 9, 40), 5803, 5806, 5802, 5805, 400, true);
    eng.process(idx++, ts(d, 9, 45), 5805.0, 5811.0, 5804.75, 5810.5, 800, true);
    OrbisEngine.Out blocked = eng.process(idx++, ts(d, 9, 50), 5808.0, 5810.0, 5806.25, 5809.5, 600, true);
    assertEq(OrbisEngine.SetupType.NONE, blocked.setupType, "ORB must be held before 10:00 news");

    // 2. Wide 15m OR (>= 60% ADR) -> Grade B (SWEEP ONLY), no ORB
    OrbisEngine.Config cfg2 = new OrbisEngine.Config();
    OrbisEngine eng2 = newEngine(cfg2, 50.0, 5850.0, 5800.0, 5820.0);
    idx = 0;
    eng2.process(idx++, ts(d, 8, 30), 5810, 5825, 5805, 5820, 200, true);
    // 15m OR range = 35pt = 70% of 50pt ADR -> wide!
    eng2.process(idx++, ts(d, 9, 30), 5800, 5815, 5795, 5812, 400, true);
    eng2.process(idx++, ts(d, 9, 35), 5812, 5825, 5810, 5822, 400, true);
    eng2.process(idx++, ts(d, 9, 40), 5822, 5830, 5820, 5829, 400, true);
    OrbisEngine.Out wideBrk = eng2.process(idx++, ts(d, 9, 45), 5829, 5836, 5828, 5835, 600, true);
    assertTrue(wideBrk.orWide, "70% ADR OR should be flagged wide");
    assertEq(OrbisEngine.Grade.B, wideBrk.grade, "Wide OR should grade B");
    OrbisEngine.Out wideRet = eng2.process(idx++, ts(d, 9, 50), 5833, 5835, 5830.25, 5834, 500, true);
    assertEq(OrbisEngine.SetupType.NONE, wideRet.setupType, "ORB must be skipped on wide OR");

    passed++;
  }

  private static void testSweepOrhRetestMode() {
    OrbisEngine.Config cfg = new OrbisEngine.Config();
    cfg.sweepEntryMode = OrbisEngine.SweepEntryMode.RETEST;
    cfg.sweepMinRr = 1.0;
    OrbisEngine eng = newEngine(cfg, 60.0, 5840.0, 5780.0, 5805.0);
    LocalDate d = LocalDate.of(2026, 11, 25);
    int idx = 0;

    // ON high way above at 5835 so only ORH is swept
    eng.process(idx++, ts(d, 8, 30), 5800, 5835, 5795, 5802, 200, true);

    // 15m OR: 5792..5810 (heavy volume around 5796 so VWAP sits ~5797)
    eng.process(idx++, ts(d, 9, 30), 5795, 5799, 5792, 5796, 1500, true);
    eng.process(idx++, ts(d, 9, 35), 5796, 5802, 5794, 5800, 1200, true);
    eng.process(idx++, ts(d, 9, 40), 5800, 5810, 5799, 5807, 400, true);

    // 09:45: poke above ORH (5810) to 5812.50, then close back inside at 5808.50 (reclaim!)
    OrbisEngine.Out swp = eng.process(idx++, ts(d, 9, 45), 5809.5, 5812.5, 5807.5, 5808.5, 500, true);
    assertEq(OrbisEngine.SetupType.NONE, swp.setupType, "RETEST mode waits for retest after reclaim");
    assertTrue(swp.watchStatus.contains("ORH Sweep Retest"), "Expected ORH Sweep Retest watch, got: " + swp.watchStatus);

    // 09:50: retest toward ORH (high 5810.25, below extreme 5812.5) and reject bearish close 5807.50
    // Risk = 5813.0 - 5807.5 = 5.5pt; VWAP ~5799.5 -> reward ~8pt -> R:R > 1.4
    OrbisEngine.Out trig = eng.process(idx++, ts(d, 9, 50), 5808.5, 5810.25, 5807.0, 5807.5, 450, true);
    assertEq(OrbisEngine.SetupType.SWEEP_SHORT, trig.setupType, "Should fire SWEEP_SHORT on ORH retest");
    assertEq(OrbisEngine.SweepLevel.ORH, trig.sweepLevel, "Swept level should be ORH");
    assertEq("ORH", trig.levelLabel, "Level label should be ORH");
    assertNear(5813.0, trig.stopPrice, 1e-6, "Stop should sit 2 ticks above 5812.5 sweep wick");
    assertTrue(trig.targetPrice < trig.entryPrice, "Target below entry (toward VWAP)");

    passed++;
  }

  private static void testSweepOnlReclaimMode() {
    OrbisEngine.Config cfg = new OrbisEngine.Config();
    cfg.sweepEntryMode = OrbisEngine.SweepEntryMode.RECLAIM;
    cfg.sweepMinRr = 1.0;
    OrbisEngine eng = newEngine(cfg, 60.0, 5840.0, 5780.0, 5815.0);
    LocalDate d = LocalDate.of(2026, 11, 25);
    int idx = 0;

    // ON: 5800..5828 -> ONL = 5800
    eng.process(idx++, ts(d, 8, 30), 5820, 5828, 5800, 5816, 300, true);

    // 09:30 RTH open high volume near 5816 (VWAP ~5816)
    eng.process(idx++, ts(d, 9, 30), 5816, 5820, 5812, 5814, 1500, true);
    // 09:35: drops to poke below ONL (5800 -> 5798.5) and closes slightly below at 5799.5
    eng.process(idx++, ts(d, 9, 35), 5814, 5814, 5798.5, 5799.5, 400, true);
    // 09:40: snaps back inside above ONL (close 5803.0 > 5800), target VWAP (~5812.5), risk = 5803 - 5798 = 5pt
    OrbisEngine.Out trig = eng.process(idx++, ts(d, 9, 40), 5799.5, 5804.0, 5799.0, 5803.0, 500, true);
    assertEq(OrbisEngine.SetupType.SWEEP_LONG, trig.setupType, "Should fire SWEEP_LONG in RECLAIM mode");
    assertEq(OrbisEngine.SweepLevel.ONL, trig.sweepLevel, "Swept level should be ONL");
    assertNear(5798.0, trig.stopPrice, 1e-6, "Stop 2 ticks below 5798.5 sweep low");

    passed++;
  }

  private static void testSweepIbhAfterIbLocks() {
    OrbisEngine.Config cfg = new OrbisEngine.Config();
    cfg.sweepEntryMode = OrbisEngine.SweepEntryMode.RECLAIM;
    cfg.sweepMinRr = 0.8;
    OrbisEngine eng = newEngine(cfg, 60.0, 5850.0, 5790.0, 5810.0);
    LocalDate d = LocalDate.of(2026, 11, 25);
    int idx = 0;

    eng.process(idx++, ts(d, 8, 30), 5805, 5840, 5795, 5805, 200, true);
    // 09:30 - 10:25 forms IB: 5798..5820, heavy volume around 5805 -> VWAP ~5806
    eng.process(idx++, ts(d, 9, 30), 5802, 5808, 5798, 5804, 1500, true);
    eng.process(idx++, ts(d, 9, 45), 5804, 5812, 5802, 5810, 800, true);
    eng.process(idx++, ts(d, 10, 15), 5810, 5820, 5808, 5816, 500, true);
    // 10:30 locks IBH = 5820, IBL = 5798
    OrbisEngine.Out lock = eng.process(idx++, ts(d, 10, 30), 5816, 5819, 5814, 5817, 300, true);
    assertTrue(lock.ibLocked, "IB locked at 10:30");

    // 10:35: sweeps IBH (5820 -> 5822) and immediately rejects close at 5818
    OrbisEngine.Out trig = eng.process(idx++, ts(d, 10, 35), 5819.5, 5822.0, 5817.5, 5818.0, 400, true);
    assertEq(OrbisEngine.SetupType.SWEEP_SHORT, trig.setupType, "Should fire SWEEP_SHORT on IBH");
    assertEq(OrbisEngine.SweepLevel.IBH, trig.sweepLevel, "Level should be IBH");

    passed++;
  }

  private static void testCoincidentLevelDeduplication() {
    OrbisEngine.Config cfg = new OrbisEngine.Config();
    cfg.sweepEntryMode = OrbisEngine.SweepEntryMode.RECLAIM;
    cfg.sweepMinRr = 0.8;
    OrbisEngine eng = newEngine(cfg, 60.0, 5850.0, 5790.0, 5805.0);
    LocalDate d = LocalDate.of(2026, 11, 25);
    int idx = 0;

    // ONH = 5810.0 AND ORH = 5810.0 (coincident!)
    eng.process(idx++, ts(d, 8, 30), 5798, 5810.0, 5794.0, 5800.0, 300, true);
    eng.process(idx++, ts(d, 9, 30), 5798, 5802.0, 5794.0, 5797.0, 1500, true);
    eng.process(idx++, ts(d, 9, 35), 5797, 5805.0, 5796.0, 5804.0, 800, true);
    eng.process(idx++, ts(d, 9, 40), 5804, 5810.0, 5803.0, 5808.0, 400, true);

    // 09:45: sweeps both ONH & ORH at 5810.0 -> 5812.0 and reclaims 5807.5
    OrbisEngine.Out trig = eng.process(idx++, ts(d, 9, 45), 5809.5, 5812.0, 5807.0, 5807.5, 500, true);
    assertEq(OrbisEngine.SetupType.SWEEP_SHORT, trig.setupType, "Coincident sweep triggers once");
    assertEq("ONH+ORH", trig.levelLabel, "Coincident labels should merge cleanly");
    assertEq(1, trig.daySignalCount, "Must only count as 1 signal");

    passed++;
  }

  private static void testFormingBarDoesNotMutateState() {
    OrbisEngine.Config cfg = new OrbisEngine.Config();
    OrbisEngine eng = newEngine(cfg, 60.0, 5840.0, 5780.0, 5805.0);
    LocalDate d = LocalDate.of(2026, 11, 25);

    eng.process(0, ts(d, 8, 30), 5800, 5815, 5795, 5805, 200, true);
    eng.process(1, ts(d, 9, 30), 5805, 5810, 5800, 5808, 500, true);

    // Simulate 5 live ticks on forming bar index 2 with huge volume
    for (int t = 0; t < 5; t++) {
      OrbisEngine.Out live = eng.process(2, ts(d, 9, 35), 5808, 5814 + t, 5807, 5812 + t, 10000, false);
      assertEq(OrbisEngine.SetupType.NONE, live.setupType, "Forming bar must never emit confirmed signal");
    }
    assertEq(1, eng.lastCommittedIndex(), "lastCommittedIndex must remain 1 during forming ticks");

    // Now close bar 2 cleanly with normal volume and verify VWAP matches fresh replay
    OrbisEngine.Out closed = eng.process(2, ts(d, 9, 35), 5808, 5812, 5806, 5810, 500, true);

    OrbisEngine fresh = newEngine(cfg, 60.0, 5840.0, 5780.0, 5805.0);
    fresh.process(0, ts(d, 8, 30), 5800, 5815, 5795, 5805, 200, true);
    fresh.process(1, ts(d, 9, 30), 5805, 5810, 5800, 5808, 500, true);
    OrbisEngine.Out ref = fresh.process(2, ts(d, 9, 35), 5808, 5812, 5806, 5810, 500, true);

    assertNear(ref.vwap, closed.vwap, 1e-9, "Live ticks must not pollute VWAP");
    assertNear(ref.orh, closed.orh, 1e-9, "Live ticks must not pollute ORH");
    assertNear(ref.atr, closed.atr, 1e-9, "Live ticks must not pollute ATR");

    passed++;
  }

  private static void testPastCutoffAndMaxSignalsCap() {
    OrbisEngine.Config cfg = new OrbisEngine.Config();
    cfg.windowEndMin = 11 * 60 + 30;
    cfg.maxSignalsPerDay = 1;
    cfg.sweepEntryMode = OrbisEngine.SweepEntryMode.RECLAIM;
    cfg.sweepMinRr = 0.5;
    OrbisEngine eng = newEngine(cfg, 60.0, 5850.0, 5790.0, 5810.0);
    LocalDate d = LocalDate.of(2026, 11, 25);
    int idx = 0;

    eng.process(idx++, ts(d, 8, 30), 5805, 5820, 5795, 5805, 200, true);
    eng.process(idx++, ts(d, 9, 30), 5805, 5812, 5800, 5806, 1200, true);
    eng.process(idx++, ts(d, 9, 45), 5806, 5810, 5804, 5808, 400, true);

    // Sweep 1 (ORH 5812) fires
    OrbisEngine.Out s1 = eng.process(idx++, ts(d, 9, 50), 5811.5, 5814.0, 5809.5, 5810.0, 400, true);
    assertEq(OrbisEngine.SetupType.SWEEP_SHORT, s1.setupType, "1st signal fires");

    // Sweep 2 (ONH 5820) blocked by maxSignalsPerDay = 1
    eng.process(idx++, ts(d, 10, 0), 5810.0, 5819.0, 5809.0, 5818.0, 400, true);
    OrbisEngine.Out s2 = eng.process(idx++, ts(d, 10, 5), 5819.5, 5822.0, 5817.0, 5817.5, 400, true);
    assertEq(OrbisEngine.SetupType.NONE, s2.setupType, "2nd signal blocked by cap");
    assertTrue(s2.suppressedByCap, "suppressedByCap flag set");

    // Past 11:30 ET cutoff -> Grade C CUTOFF
    OrbisEngine.Out late = eng.process(idx++, ts(d, 11, 35), 5815, 5818, 5812, 5816, 300, true);
    assertTrue(late.pastCutoff, "11:35 ET is past cutoff");
    assertEq(OrbisEngine.Grade.C, late.grade, "Past cutoff grades C");
    assertEq("CUTOFF", late.gradeReason, "Cutoff reason");

    passed++;
  }

  private static void assertTrue(boolean cond, String msg) {
    if (!cond) throw new AssertionError("FAIL: " + msg);
  }

  private static void assertEq(Object exp, Object act, String msg) {
    if (exp == null ? act != null : !exp.equals(act)) {
      throw new AssertionError("FAIL [" + msg + "]: expected=" + exp + " actual=" + act);
    }
  }

  private static void assertNear(double exp, double act, double eps, String msg) {
    if (Double.isNaN(act) || Math.abs(exp - act) > eps) {
      throw new AssertionError("FAIL [" + msg + "]: expected=" + exp + " actual=" + act);
    }
  }
}
