import java.awt.*;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import javax.imageio.ImageIO;

/** Synthetic setup probe, excluded from holdout quality metrics. */
class OcrSmoke {
    public static void main(String[] args) throws Exception {
        Path output=Path.of("work/r4/ocr-smoke.png");
        var image=new BufferedImage(1500,650,BufferedImage.TYPE_INT_RGB);
        var graphics=image.createGraphics();graphics.setColor(Color.WHITE);graphics.fillRect(0,0,1500,650);
        graphics.setColor(Color.BLACK);graphics.setFont(new Font("Microsoft YaHei",Font.PLAIN,42));
        graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        String[] lines={"合成测试合同 Synthetic Contract","CN-US STANDARD PARCEL CNY","首重 500 g 28.00 CNY","续重 100 g 4.00 CNY","偏远费 12.00 CNY"};
        for(int i=0;i<lines.length;i++)graphics.drawString(lines[i],50,90+i*100);
        graphics.dispose();ImageIO.write(image,"png",output.toFile());
    }
}
