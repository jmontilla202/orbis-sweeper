package com.orbis.sweeper;

import com.motivewave.platform.sdk.common.DrawContext;
import com.motivewave.platform.sdk.common.Enums$Position;
import com.motivewave.platform.sdk.draw.Figure;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;

/**
 * Minimal, translucent screen-anchored HUD card showing premarket metrics,
 * directional bias, A/B/C morning grade, and active setup watch status.
 */
public final class HudOverlay extends Figure {

  private static final int MARGIN = 10;
  private static final int PAD_X = 11;
  private static final int PAD_Y = 8;
  private static final int LINE_GAP = 4;
  private static final int STRIPE_W = 3;

  // Color palette (muted, low visual noise)
  private static final Color COL_GREEN = new Color(34, 197, 94);
  private static final Color COL_AMBER = new Color(245, 158, 11);
  private static final Color COL_RED = new Color(239, 68, 68);
  private static final Color COL_CYAN = new Color(56, 189, 248);

  private boolean visible = true;
  private boolean compact = false;
  private Enums$Position corner = Enums$Position.TOP_RIGHT;
  private int opacity = 210; // 0..255
  private Font baseFont = new Font(Font.SANS_SERIF, Font.PLAIN, 11);
  private Font boldFont = new Font(Font.SANS_SERIF, Font.BOLD, 11);

  // Snapshot rendered on paint
  private OrbisEngine.Grade grade = OrbisEngine.Grade.B;
  private OrbisEngine.Bias bias = OrbisEngine.Bias.NEUTRAL;
  private String gradeText = "GRADE B";
  private String biasText = "NEUTRAL (0)";
  private String row2 = "WIN 09:30-11:30 ET · NEWS NONE · 0/2";
  private String row3 = "ON n/a · GAP n/a";
  private String row4 = "OR forming · VWAP n/a";
  private String row5 = "LEAN: WAIT 09:30 · Idle";
  private boolean highlightWatch = false;
  private boolean overTradeCap = false;

  public void setVisible(boolean visible) {
    this.visible = visible;
  }

  public void setCompact(boolean compact) {
    this.compact = compact;
  }

  public void setCorner(Enums$Position corner) {
    this.corner = corner == null ? Enums$Position.TOP_RIGHT : corner;
  }

  public void setOpacity(int opacity) {
    this.opacity = Math.max(40, Math.min(255, opacity));
  }

  public void setFont(Font f) {
    if (f == null) return;
    this.baseFont = f.deriveFont(Font.PLAIN);
    this.boldFont = f.deriveFont(Font.BOLD);
  }

  public void update(OrbisEngine.Out out, OrbisEngine.Config cfg) {
    if (out == null || cfg == null) return;
    this.grade = out.grade;
    this.bias = out.bias;

    String reason = (out.gradeReason == null || out.gradeReason.isEmpty()) ? "" : " · " + out.gradeReason;
    this.gradeText = "GRADE " + out.grade.name() + reason;

    String scoreSign = out.biasScore > 0 ? ("+" + out.biasScore) : String.valueOf(out.biasScore);
    this.biasText = out.bias.name() + " (" + scoreSign + ")";

    // Row 2: Window / News / Setup Counter
    String winStr;
    if (!out.inRth) winStr = "PREMARKET";
    else if (out.pastCutoff) winStr = "PAST CUTOFF";
    else winStr = fmtMin(cfg.rthOpenMin) + "-" + fmtMin(cfg.windowEndMin) + " ET";

    String newsStr = switch (cfg.newsMode) {
      case NONE -> "NEWS NONE";
      case N0945 -> "NEWS 09:45";
      case N1000 -> "NEWS 10:00";
      case BOTH -> "NEWS 9:45/10";
    };
    int capDisplay = cfg.maxSignalsPerDay > 0 ? cfg.maxSignalsPerDay : 2;
    this.overTradeCap = out.daySignalCount >= capDisplay;
    this.row2 = winStr + "  ·  " + newsStr + "  ·  SETUPS " + out.daySignalCount + "/" + capDisplay;

    // Row 3: Overnight / Gap / Prior Day context
    String onPart;
    if (!out.hasOn) {
      onPart = "ON n/a (ETH off)";
    } else if (!Double.isNaN(out.onAdrPct)) {
      int pct = (int) Math.round(out.onAdrPct * 100.0);
      int clv = (int) Math.round(out.onClv * 100.0);
      onPart = "ON " + pct + "% ADR" + (out.onExhausted ? "!" : "") + " · CLV " + clv + "%";
    } else {
      int clv = (int) Math.round(out.onClv * 100.0);
      onPart = "ON " + fmtPts(out.onRange) + "pt · CLV " + clv + "%";
    }
    String gapPart;
    if (out.hasPriorDay && !Double.isNaN(out.gapPts)) {
      String pd = switch (out.openVsPrior) {
        case ABOVE_PDH -> ">PDH";
        case BELOW_PDL -> "<PDL";
        case INSIDE_PD -> "In PD";
        default -> "";
      };
      String sign = out.gapPts >= 0 ? "+" : "";
      gapPart = "GAP " + sign + fmtPts(out.gapPts) + (pd.isEmpty() ? "" : " " + pd);
    } else {
      gapPart = "PD n/a";
    }
    this.row3 = onPart + "  ·  " + gapPart;

    // Row 4: 15m OR + VWAP
    String orPart;
    if (!out.inRth) {
      orPart = "OR pending";
    } else if (!out.orLocked) {
      orPart = "OR forming (" + fmtPts(out.orRange) + "pt)";
    } else if (!Double.isNaN(out.orAdrPct)) {
      int pct = (int) Math.round(out.orAdrPct * 100.0);
      String qual = out.orChoppy ? "Chop" : (out.orWide ? "Wide" : (out.orCompressed ? "Tight" : "OK"));
      orPart = "OR " + pct + "% ADR (" + qual + ")";
    } else {
      String qual = out.orChoppy ? "Chop" : "OK";
      orPart = "OR " + fmtPts(out.orRange) + "pt (" + qual + ")";
    }
    String vwapPart;
    if (Double.isNaN(out.vwap)) {
      vwapPart = "VWAP n/a";
    } else {
      String side = out.aboveVwap ? "Above" : "Below";
      String slope = out.vwapFlat ? "Flat" : (out.vwapSlopeNorm > 0 ? "Up" : "Dn");
      vwapPart = "VWAP " + side + " (" + slope + ")";
    }
    this.row4 = orPart + "  ·  " + vwapPart;

    // Row 5: Playbook Lean & Live Watch
    String watch = out.watchStatus == null ? "Idle" : out.watchStatus;
    this.highlightWatch = watch.startsWith("WATCH:") || watch.startsWith("SIGNAL:") || watch.startsWith("POKE:");
    this.row5 = out.playbookLean + "  ·  " + watch;
  }

  @Override
  public boolean isVisible(DrawContext ctx) {
    return visible;
  }

  @Override
  public boolean contains(double x, double y, DrawContext ctx) {
    return false;
  }

  @Override
  public void layout(DrawContext ctx) {
    if (!visible) return;
    Rectangle b = ctx.getBounds();
    if (b == null) return;
    // Exact box size is measured with FontMetrics in draw(); store rough bounds
    setBounds(new Rectangle2D.Double(b.x, b.y, 1, 1));
  }

  @Override
  public void draw(Graphics2D gc, DrawContext ctx) {
    if (!visible) return;
    Rectangle b = ctx.getBounds();
    if (b == null || b.width < 120 || b.height < 80) return;

    boolean dark = ctx.getDefaults() == null || ctx.getDefaults().isDarkTheme();
    Color bg = dark
        ? new Color(17, 21, 28, opacity)
        : new Color(248, 250, 252, Math.min(240, opacity + 25));
    Color border = dark
        ? new Color(55, 65, 81, Math.min(255, opacity))
        : new Color(203, 213, 225, 220);
    Color fgPrimary = dark ? new Color(229, 231, 235) : new Color(17, 24, 39);
    Color fgMuted = dark ? new Color(156, 163, 175) : new Color(75, 85, 99);

    Color gradeCol = switch (grade) {
      case A -> COL_GREEN;
      case B -> COL_AMBER;
      case C -> COL_RED;
    };
    Color biasCol = switch (bias) {
      case BULL -> COL_GREEN;
      case BEAR -> COL_RED;
      case NEUTRAL -> fgMuted;
    };

    Object oldAA = gc.getRenderingHint(RenderingHints.KEY_ANTIALIASING);
    Object oldTextAA = gc.getRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING);
    gc.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    gc.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

    FontMetrics fmPlain = gc.getFontMetrics(baseFont);
    FontMetrics fmBold = gc.getFontMetrics(boldFont);
    int lineH = fmPlain.getHeight();
    int ascent = fmPlain.getAscent();

    String headerLeft = "ORBIS  ";
    String headerSep = "  │  ";
    int headerW = fmBold.stringWidth(headerLeft)
        + fmBold.stringWidth(gradeText)
        + fmPlain.stringWidth(headerSep)
        + fmBold.stringWidth(biasText);

    int maxW = headerW;
    if (!compact) {
      maxW = Math.max(maxW, fmPlain.stringWidth(row2));
      maxW = Math.max(maxW, fmPlain.stringWidth(row3));
      maxW = Math.max(maxW, fmPlain.stringWidth(row4));
    } else {
      maxW = Math.max(maxW, fmPlain.stringWidth(row4));
    }
    maxW = Math.max(maxW, fmBold.stringWidth(row5));

    int numLines = compact ? 3 : 5;
    double cardW = STRIPE_W + PAD_X * 2.0 + maxW;
    double cardH = PAD_Y * 2.0 + numLines * lineH + (numLines - 1) * LINE_GAP;

    boolean isLeft = corner == Enums$Position.TOP_LEFT || corner == Enums$Position.BOTTOM_LEFT;
    boolean isTop = corner == Enums$Position.TOP_LEFT || corner == Enums$Position.TOP_RIGHT;
    double x = isLeft ? b.x + MARGIN : b.x + b.width - cardW - MARGIN;
    double y = isTop ? b.y + MARGIN : b.y + b.height - cardH - MARGIN;
    if (x < b.x + 2) x = b.x + 2;
    if (y < b.y + 2) y = b.y + 2;

    // Card background + thin border
    RoundRectangle2D card = new RoundRectangle2D.Double(x, y, cardW, cardH, 8, 8);
    gc.setColor(bg);
    gc.fill(card);
    gc.setColor(border);
    gc.setStroke(new BasicStroke(1f));
    gc.draw(card);

    // Left grade accent stripe
    gc.setColor(gradeCol);
    gc.fill(new RoundRectangle2D.Double(x + 1, y + 3, STRIPE_W, cardH - 6, 3, 3));

    int tx = (int) Math.round(x + STRIPE_W + PAD_X);
    int ty = (int) Math.round(y + PAD_Y + ascent);

    // Row 1: ORBIS | GRADE X · REASON | BIAS
    gc.setFont(boldFont);
    gc.setColor(fgPrimary);
    gc.drawString(headerLeft, tx, ty);
    int cx = tx + fmBold.stringWidth(headerLeft);

    gc.setColor(gradeCol);
    gc.drawString(gradeText, cx, ty);
    cx += fmBold.stringWidth(gradeText);

    gc.setFont(baseFont);
    gc.setColor(fgMuted);
    gc.drawString(headerSep, cx, ty);
    cx += fmPlain.stringWidth(headerSep);

    gc.setFont(boldFont);
    gc.setColor(biasCol);
    gc.drawString(biasText, cx, ty);

    if (!compact) {
      // Row 2
      ty += lineH + LINE_GAP;
      gc.setFont(baseFont);
      gc.setColor(overTradeCap ? COL_AMBER : fgMuted);
      gc.drawString(row2, tx, ty);

      // Row 3
      ty += lineH + LINE_GAP;
      gc.setColor(fgMuted);
      gc.drawString(row3, tx, ty);
    }

    // Row 4: OR + VWAP
    ty += lineH + LINE_GAP;
    gc.setFont(baseFont);
    gc.setColor(fgPrimary);
    gc.drawString(row4, tx, ty);

    // Row 5: Playbook Lean + Watch status
    ty += lineH + LINE_GAP;
    gc.setFont(highlightWatch ? boldFont : baseFont);
    gc.setColor(highlightWatch ? COL_CYAN : fgPrimary);
    gc.drawString(row5, tx, ty);

    setBounds(new Rectangle2D.Double(x, y, cardW, cardH));
    gc.setRenderingHint(RenderingHints.KEY_ANTIALIASING, oldAA);
    gc.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, oldTextAA);
  }

  private static String fmtMin(int mins) {
    int h = (mins / 60) % 24;
    int m = mins % 60;
    return String.format("%02d:%02d", h, m);
  }

  private static String fmtPts(double v) {
    if (Double.isNaN(v)) return "n/a";
    if (Math.abs(v) >= 100.0) return String.format("%.0f", v);
    return String.format("%.1f", v);
  }
}
