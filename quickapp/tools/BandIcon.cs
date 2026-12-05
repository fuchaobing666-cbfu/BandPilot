using System;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.IO;

public class BandIcon
{
    const int S = 4;

    static GraphicsPath RoundRect(float x, float y, float w, float h, float r)
    {
        var p = new GraphicsPath();
        float d = r * 2;
        p.AddArc(x, y, d, d, 180, 90);
        p.AddArc(x + w - d, y, d, d, 270, 90);
        p.AddArc(x + w - d, y + h - d, d, d, 0, 90);
        p.AddArc(x, y + h - d, d, d, 90, 90);
        p.CloseFigure();
        return p;
    }

    public static void Make(string path, string c1, string c2, string fg, string screen, string bar)
    {
        int size = 108 * S;
        var bmp = new Bitmap(size, size, PixelFormat.Format32bppArgb);
        var g = Graphics.FromImage(bmp);
        g.SmoothingMode = SmoothingMode.AntiAlias;
        g.InterpolationMode = InterpolationMode.HighQualityBicubic;
        g.PixelOffsetMode = PixelOffsetMode.HighQuality;
        g.Clear(Color.Transparent);

        var rect = new RectangleF(6 * S, 6 * S, 96 * S, 96 * S);
        var circle = new GraphicsPath();
        circle.AddEllipse(rect);
        g.SetClip(circle);

        var bg = new LinearGradientBrush(rect, ColorTranslator.FromHtml(c1), ColorTranslator.FromHtml(c2), 45f);
        g.FillRectangle(bg, rect);
        bg.Dispose();

        var hlPath = new GraphicsPath();
        hlPath.AddEllipse(24 * S, 10 * S, 74 * S, 64 * S);
        var hl = new PathGradientBrush(hlPath);
        hl.CenterColor = Color.FromArgb(70, 255, 255, 255);
        hl.SurroundColors = new[] { Color.FromArgb(0, 255, 255, 255) };
        g.FillPath(hl, hlPath);
        hl.Dispose();
        hlPath.Dispose();

        g.ResetClip();

        var ring = new Pen(Color.FromArgb(55, 255, 255, 255), 1.2f * S);
        g.DrawEllipse(ring, 6 * S, 6 * S, 96 * S, 96 * S);
        ring.Dispose();

        var fgColor = ColorTranslator.FromHtml(fg);
        var bodyBrush = new SolidBrush(fgColor);
        var tabColor = Color.FromArgb(190, fgColor);
        var tabBrush = new SolidBrush(tabColor);

        var tabTop = RoundRect(44 * S, 29 * S, 20 * S, 10 * S, 4 * S);
        var tabBottom = RoundRect(44 * S, 91 * S, 20 * S, 10 * S, 4 * S);
        g.FillPath(tabBrush, tabTop);
        g.FillPath(tabBrush, tabBottom);

        var body = RoundRect(35 * S, 35 * S, 38 * S, 60 * S, 9 * S);
        g.FillPath(bodyBrush, body);

        var scr = RoundRect(41 * S, 42 * S, 26 * S, 46 * S, 5 * S);
        var scrBrush = new SolidBrush(ColorTranslator.FromHtml(screen));
        g.FillPath(scrBrush, scr);

        var barBrush = new SolidBrush(ColorTranslator.FromHtml(bar));
        foreach (float yy in new float[] { 52, 60, 68 })
        {
            var bp = RoundRect(47 * S, yy * S, 14 * S, 3.4f * S, 1.7f * S);
            g.FillPath(barBrush, bp);
            bp.Dispose();
        }

        var wifiPen = new Pen(fgColor, 2.6f * S);
        wifiPen.LineJoin = LineJoin.Round;
        foreach (float rad in new float[] { 7, 13, 19 })
        {
            g.DrawArc(wifiPen, (80 - rad) * S, (40 - rad) * S, 2 * rad * S, 2 * rad * S, 210, 120);
        }
        wifiPen.Dispose();

        var dot = new GraphicsPath();
        dot.AddEllipse(78.2f * S, 38.2f * S, 3.6f * S, 3.6f * S);
        g.FillPath(barBrush, dot);
        dot.Dispose();

        g.Dispose();
        body.Dispose(); bodyBrush.Dispose();
        scr.Dispose(); scrBrush.Dispose();
        barBrush.Dispose();
        tabTop.Dispose(); tabBottom.Dispose(); tabBrush.Dispose();
        circle.Dispose();

        var small = new Bitmap(108, 108, PixelFormat.Format32bppArgb);
        var g2 = Graphics.FromImage(small);
        g2.InterpolationMode = InterpolationMode.HighQualityBicubic;
        g2.PixelOffsetMode = PixelOffsetMode.HighQuality;
        g2.SmoothingMode = SmoothingMode.HighQuality;
        g2.Clear(Color.Transparent);
        g2.DrawImage(bmp, new Rectangle(0, 0, 108, 108));
        g2.Dispose();
        small.Save(path, ImageFormat.Png);
        small.Dispose();
        bmp.Dispose();
    }

    public static void Contact(string path, string[] files)
    {
        var sheet = new Bitmap(432, 432, PixelFormat.Format32bppArgb);
        var g = Graphics.FromImage(sheet);
        g.Clear(Color.FromArgb(255, 30, 36, 42));
        g.SmoothingMode = SmoothingMode.HighQuality;
        g.InterpolationMode = InterpolationMode.HighQualityBicubic;
        for (int i = 0; i < files.Length && i < 4; i++)
        {
            var img = Image.FromFile(files[i]);
            int x = (i % 2) * 216 + 18;
            int y = (i / 2) * 216 + 18;
            g.DrawImage(img, new Rectangle(x, y, 180, 180));
            img.Dispose();
        }
        g.Dispose();
        sheet.Save(path, ImageFormat.Png);
        sheet.Dispose();
    }
}
