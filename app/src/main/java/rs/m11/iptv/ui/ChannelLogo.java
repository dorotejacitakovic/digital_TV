package rs.m11.iptv.ui;

import android.content.Context;
import android.graphics.Typeface;
import android.widget.TextView;

/**
 * Logo kanala (gore desno, iznad oznake LIVE / ODLOŽENO): naziv kanala ispisan fontom tog kanala, bez okvira.
 * Font se bira po id-ju servisa (ch1–ch8), a naziv dolazi iz kataloga. Samo prikaz, bez logike.
 */
final class ChannelLogo extends TextView {

    ChannelLogo(Context c) {
        super(c);
        setTextColor(Ui.TEXT);
        setIncludeFontPadding(false);
        setSingleLine(true);
        setShadowLayer(Ui.dp(c, 6), 0, Ui.dp(c, 1), 0xE6000000); // čitljivo i preko svetle slike
    }

    /** Postavlja kanal: naziv i font kanala. */
    void setChannel(String serviceId, String channelName) {
        String n = channelName == null ? "" : channelName;
        float sp = 30;
        float spacing = 0;
        Typeface tf;
        switch (serviceId == null ? "" : serviceId) {
            case "ch1": tf = Typeface.create("sans-serif-black", Typeface.ITALIC); break;          // KvizTV
            case "ch2": tf = Typeface.create("casual", Typeface.BOLD); sp = 32; break;              // Ultra
            case "ch3": tf = Typeface.create("sans-serif-condensed", Typeface.BOLD_ITALIC); spacing = 0.04f; break; // Sport TV
            case "ch4": tf = Typeface.create("monospace", Typeface.BOLD); sp = 28; break;           // ScienceLAB
            case "ch5": tf = Typeface.create("serif", Typeface.BOLD); spacing = 0.06f; break;       // NatGeo
            case "ch6": tf = Typeface.create("sans-serif-smallcaps", Typeface.NORMAL); sp = 32; break; // Animal planet
            case "ch7": tf = Typeface.create("sans-serif-condensed", Typeface.BOLD); spacing = -0.02f; break; // 24Kitchen
            case "ch8": tf = Typeface.create("cursive", Typeface.BOLD); sp = 36; break;             // Apple TV
            default: tf = Typeface.create("sans-serif-medium", Typeface.NORMAL); break;
        }
        setTypeface(tf);
        setTextSize(sp);
        setLetterSpacing(spacing);
        setText(n);
        setContentDescription("Kanal " + n);
    }
}
