package com.ytdl.gui;

import javax.swing.Icon;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;

/**
 * Crisp Java2D vector icons (HiDPI-safe, zero external image dependencies).
 */
public final class Icons {

    private Icons() {
    }

    public static Icon appLogo(int size) {
        return new VectorIcon(size, size) {
            @Override
            protected void paint(Graphics2D g2, int x, int y, int w, int h) {
                g2.setPaint(new GradientPaint(x, y, Theme.ACCENT_BLUE, x + w, y + h, Theme.ACCENT_VIOLET));
                g2.fillRoundRect(x, y, w, h, w / 3, h / 3);

                g2.setColor(Color.WHITE);
                g2.setStroke(new BasicStroke(Math.max(1.8f, w * 0.09f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                int cx = x + w / 2;
                int top = y + (int) (h * 0.26);
                int mid = y + (int) (h * 0.62);
                int arrowW = (int) (w * 0.22);
                g2.drawLine(cx, top, cx, mid);
                g2.drawLine(cx - arrowW, mid - arrowW, cx, mid);
                g2.drawLine(cx + arrowW, mid - arrowW, cx, mid);

                int baseY = y + (int) (h * 0.76);
                g2.drawLine(x + (int) (w * 0.26), baseY, x + (int) (w * 0.74), baseY);
            }
        };
    }

    public static Icon download(int size, Color color) {
        return new VectorIcon(size, size) {
            @Override
            protected void paint(Graphics2D g2, int x, int y, int w, int h) {
                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                int cx = x + w / 2;
                g2.drawLine(cx, y + 2, cx, y + h - 6);
                g2.drawLine(cx - 4, y + h - 9, cx, y + h - 5);
                g2.drawLine(cx + 4, y + h - 9, cx, y + h - 5);
                g2.drawLine(x + 3, y + h - 2, x + w - 3, y + h - 2);
            }
        };
    }

    public static Icon bolt(int size, Color color) {
        return new VectorIcon(size, size) {
            @Override
            protected void paint(Graphics2D g2, int x, int y, int w, int h) {
                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                Path2D p = new Path2D.Double();
                p.moveTo(x + w * 0.58, y + h * 0.12);
                p.lineTo(x + w * 0.24, y + h * 0.56);
                p.lineTo(x + w * 0.52, y + h * 0.56);
                p.lineTo(x + w * 0.42, y + h * 0.88);
                p.lineTo(x + w * 0.76, y + h * 0.44);
                p.lineTo(x + w * 0.48, y + h * 0.44);
                p.closePath();
                g2.draw(p);
            }
        };
    }

    public static Icon checkCircle(int size, Color color) {
        return new VectorIcon(size, size) {
            @Override
            protected void paint(Graphics2D g2, int x, int y, int w, int h) {
                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.drawOval(x + 2, y + 2, w - 4, h - 4);
                g2.drawLine(x + 5, y + h / 2, x + w / 2 - 1, y + h - 5);
                g2.drawLine(x + w / 2 - 1, y + h - 5, x + w - 4, y + 5);
            }
        };
    }

    public static Icon terminal(int size, Color color) {
        return new VectorIcon(size, size) {
            @Override
            protected void paint(Graphics2D g2, int x, int y, int w, int h) {
                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.drawRoundRect(x + 2, y + 3, w - 4, h - 6, 3, 3);
                g2.drawLine(x + 5, y + 7, x + 8, y + 9);
                g2.drawLine(x + 8, y + 9, x + 5, y + 11);
                g2.drawLine(x + 10, y + 11, x + w - 5, y + 11);
            }
        };
    }

    public static Icon sliders(int size, Color color) {
        return new VectorIcon(size, size) {
            @Override
            protected void paint(Graphics2D g2, int x, int y, int w, int h) {
                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                int y1 = y + 4;
                int y2 = y + h / 2;
                int y3 = y + h - 4;
                g2.drawLine(x + 2, y1, x + w - 2, y1);
                g2.drawLine(x + 2, y2, x + w - 2, y2);
                g2.drawLine(x + 2, y3, x + w - 2, y3);
                g2.fillOval(x + 5, y1 - 2, 4, 4);
                g2.fillOval(x + w - 9, y2 - 2, 4, 4);
                g2.fillOval(x + 7, y3 - 2, 4, 4);
            }
        };
    }

    public static Icon search(int size, Color color) {
        return new VectorIcon(size, size) {
            @Override
            protected void paint(Graphics2D g2, int x, int y, int w, int h) {
                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                int r = (int) (Math.min(w, h) * 0.56);
                g2.drawOval(x + 2, y + 2, r, r);
                int sx = x + 2 + (int) (r * 0.82);
                int sy = y + 2 + (int) (r * 0.82);
                g2.drawLine(sx, sy, x + w - 2, y + h - 2);
            }
        };
    }

    public static Icon torrent(int size, Color color) {
        return new VectorIcon(size, size) {
            @Override
            protected void paint(Graphics2D g2, int x, int y, int w, int h) {
                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                int cx = x + w / 2;
                int cy = y + h / 2;
                g2.drawOval(x + 2, y + 2, w - 4, h - 4);
                g2.drawLine(cx, y + 4, cx, y + h - 4);
                g2.drawLine(cx - 3, cy + 1, cx, y + h - 4);
                g2.drawLine(cx + 3, cy + 1, cx, y + h - 4);
            }
        };
    }

    public static Icon folder(int size, Color color) {
        return new VectorIcon(size, size) {
            @Override
            protected void paint(Graphics2D g2, int x, int y, int w, int h) {
                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                Path2D p = new Path2D.Double();
                p.moveTo(x + 2, y + 4);
                p.lineTo(x + 6, y + 4);
                p.lineTo(x + 8, y + 6);
                p.lineTo(x + w - 2, y + 6);
                p.lineTo(x + w - 2, y + h - 3);
                p.lineTo(x + 2, y + h - 3);
                p.closePath();
                g2.draw(p);
            }
        };
    }

    public static Icon pause(int size, Color color) {
        return new VectorIcon(size, size) {
            @Override
            protected void paint(Graphics2D g2, int x, int y, int w, int h) {
                g2.setColor(color);
                int barW = Math.max(2, w / 5);
                int barH = h - 6;
                g2.fillRoundRect(x + w / 3 - barW / 2, y + 3, barW, barH, 2, 2);
                g2.fillRoundRect(x + (w * 2) / 3 - barW / 2, y + 3, barW, barH, 2, 2);
            }
        };
    }

    public static Icon play(int size, Color color) {
        return new VectorIcon(size, size) {
            @Override
            protected void paint(Graphics2D g2, int x, int y, int w, int h) {
                g2.setColor(color);
                Path2D p = new Path2D.Double();
                p.moveTo(x + 4, y + 3);
                p.lineTo(x + w - 3, y + h / 2.0);
                p.lineTo(x + 4, y + h - 3);
                p.closePath();
                g2.fill(p);
            }
        };
    }

    public static Icon close(int size, Color color) {
        return new VectorIcon(size, size) {
            @Override
            protected void paint(Graphics2D g2, int x, int y, int w, int h) {
                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.drawLine(x + 4, y + 4, x + w - 4, y + h - 4);
                g2.drawLine(x + w - 4, y + 4, x + 4, y + h - 4);
            }
        };
    }

    public static Icon nasServer(int size, Color color) {
        return new VectorIcon(size, size) {
            @Override
            protected void paint(Graphics2D g2, int x, int y, int w, int h) {
                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                int halfH = (h - 5) / 2;
                // Upper NAS bay
                g2.drawRoundRect(x + 2, y + 2, w - 4, halfH, 3, 3);
                g2.fillOval(x + 5, y + 2 + halfH / 2 - 1, 2, 2);
                g2.drawLine(x + w - 7, y + 2 + halfH / 2, x + w - 5, y + 2 + halfH / 2);
                // Lower NAS bay
                int y2 = y + 3 + halfH;
                g2.drawRoundRect(x + 2, y2, w - 4, halfH, 3, 3);
                g2.fillOval(x + 5, y2 + halfH / 2 - 1, 2, 2);
                g2.drawLine(x + w - 7, y2 + halfH / 2, x + w - 5, y2 + halfH / 2);
            }
        };
    }

    public static Icon dot(int size, Color color) {
        return new VectorIcon(size, size) {
            @Override
            protected void paint(Graphics2D g2, int x, int y, int w, int h) {
                g2.setColor(color);
                g2.fillOval(x + 1, y + 1, w - 2, h - 2);
            }
        };
    }

    private abstract static class VectorIcon implements Icon {
        private final int width;
        private final int height;

        VectorIcon(int width, int height) {
            this.width = width;
            this.height = height;
        }

        protected abstract void paint(Graphics2D g2, int x, int y, int w, int h);

        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
                paint(g2, x, y, width, height);
            } finally {
                g2.dispose();
            }
        }

        @Override
        public int getIconWidth() {
            return width;
        }

        @Override
        public int getIconHeight() {
            return height;
        }
    }
}
