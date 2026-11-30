package com.orbis.sweeper;

import com.motivewave.platform.sdk.common.DrawContext;
import com.motivewave.platform.sdk.draw.Figure;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Stroke;
import java.awt.geom.Rectangle2D;

/**
 * Minimal horizontal price-level line rendered as an underlay (behind candles)
 * with a tiny right-aligned micro label (e.g. ONH, ORH, IBH) for zero clutter.
 */
public final class LevelLineFigure extends Figure {

  private final long startTime;
  private final long endTime;
  private final double price;
  private final String tag;
  private final Color color;
  private final Stroke stroke;
  private final Font font;
  private final boolean extendRight;

  public LevelLineFigure(long startTime, long endTime, double price, String tag,
                         Color color, float width, float[] dash, Font font,
                         boolean extendRight) {
    this.startTime = startTime;
    this.endTime = endTime;
    this.price = price;
    this.tag = tag == null ? "" : tag;
    this.color = color;
    this.stroke = (dash == null || dash.length == 0)
        ? new BasicStroke(width, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER)
        : new BasicStroke(width, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, dash, 0f);
    this.font = font != null ? font : new Font(Font.SANS_SERIF, Font.PLAIN, 10);
    this.extendRight = extendRight;
    setUnderlay(true);
  }

  @Override
  public boolean contains(double x, double y, DrawContext ctx) {
    return false;
  }

  @Override
  public boolean isVisible(DrawContext ctx) {
    if (Double.isNaN(price)) return false;
    Rectangle b = ctx.getBounds();
    if (b == null) return false;
    int y = ctx.translateValue(price);
    return y >= b.y - 16 && y <= b.y + b.height + 16;
  }

  @Override
  public void layout(DrawContext ctx) {
    Rectangle b = ctx.getBounds();
    if (b == null || Double.isNaN(price)) return;
    int x1 = ctx.translateTime(startTime);
    int x2 = extendRight ? (b.x + b.width - 4) : ctx.translateTime(endTime);
    int y = ctx.translateValue(price);
    int left = Math.min(x1, x2);
    int w = Math.max(1, Math.abs(x2 - x1));
    setBounds(new Rectangle2D.Double(left, y - 8, w, 16));
  }

  @Override
  public void draw(Graphics2D gc, DrawContext ctx) {
    if (Double.isNaN(price)) return;
    Rectangle b = ctx.getBounds();
    if (b == null) return;

    int y = ctx.translateValue(price);
    if (y < b.y - 16 || y > b.y + b.height + 16) return;

    int rawX1 = ctx.translateTime(startTime);
    int rawX2 = extendRight ? (b.x + b.width - 6) : ctx.translateTime(endTime);
    if (rawX2 < b.x || rawX1 > b.x + b.width) return;

    int x1 = Math.max(b.x, rawX1);
    int x2 = Math.min(b.x + b.width - 4, rawX2);
    if (x2 <= x1 + 2) return;

    Stroke oldStroke = gc.getStroke();
    Color oldColor = gc.getColor();
    Object oldTextAA = gc.getRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING);

    gc.setColor(color);
    gc.setStroke(stroke);
    gc.drawLine(x1, y, x2, y);

    if (!tag.isEmpty()) {
      gc.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
      gc.setFont(font);
      FontMetrics fm = gc.getFontMetrics(font);
      int tw = fm.stringWidth(tag);
      int lx = Math.max(x1 + 2, x2 - tw - 2);
      int ly = y - 3;
      if (ly < b.y + fm.getAscent()) ly = y + fm.getAscent() + 2;
      gc.drawString(tag, lx, ly);
      gc.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, oldTextAA);
    }

    gc.setStroke(oldStroke);
    gc.setColor(oldColor);
  }
}
