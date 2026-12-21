package dev.gyattodash.app

/**
 * The Credits popup's copy and clickable sources, kept free of Compose and
 * Android types so the researched facts and the six URLs are pinned by a plain
 * JVM test. Copy follows the shared dashboard-design credits research note
 * (2026-12-20): only verified team and car-level credits, never invented
 * individual gauge-face designers or suppliers.
 */
data class CreditEntry(
    val heading: String,
    val body: String,
)

data class CreditSource(
    /** Accessible link text naming the publisher and source document. */
    val label: String,
    val url: String,
)

object CreditsContent {
    const val title = "Credits"

    const val intro =
        "Thank you. Gyatt-O-Dash is a fan-made tribute: our dashboards are original " +
            "re-creations inspired by three real instrument clusters, and we thank the " +
            "people behind them."

    val entries: List<CreditEntry> = listOf(
        CreditEntry(
            heading = "Nissan 300ZX Z31 (1984–1989)",
            body = "The Z31's optional digital cluster — sweeping tachometer, digital " +
                "speed and trip computer — was created by Nissan's design and engineering " +
                "teams. We could not verify individual names or a supplier, so we thank " +
                "the team as a whole.",
        ),
        CreditEntry(
            heading = "Mazda RX-7 FD (1992–2002)",
            body = "The factory FD cluster was analog, built around a large central " +
                "tachometer. Mazda's official design history lists Yasushi Nakamuta as " +
                "having worked on the exterior and interior design of the third-generation " +
                "RX-7, and Yoichi Sato was the car's chief designer. We found no separate " +
                "credit for the gauge faces.",
        ),
        CreditEntry(
            heading = "Honda S2000 AP1 (1999–2003) and AP2 (2004–2009)",
            body = "Honda's Formula 1-inspired digital panel was developed under chief " +
                "engineer Shigeru Uehara, with interior development led by Yoshinori Asahi " +
                "and exterior design by Daisuke Sawai.",
        ),
    )

    const val closing =
        "Finally, thank you to the many designers, engineers, artists and craftspeople " +
            "across the automotive industry whose work shapes great dashboards."

    val sources: List<CreditSource> = listOf(
        CreditSource(
            label = "Nissan Global Newsroom — Z special edition anniversary models: " +
                "a look back (Apr 16, 2019)",
            url = "https://global.nissannews.com/en/releases/" +
                "z-special-edition-anniversary-models-a-look-back",
        ),
        CreditSource(
            label = "Mazda Newsroom — Mazda Design Workshop 2010 press kit, p. 23 " +
                "(Sept 2010)",
            url = "https://newsroom.mazda.com/apis/download?asset_id=9196&lang_kbn=en",
        ),
        CreditSource(
            label = "Mazda Newsroom — The New Mazda RX-7 Powered by 280 PS Rotary Engine " +
                "(Dec 15, 1998)",
            url = "https://newsroom.mazda.com/en/publicity/release/1998/9812/981215be.html",
        ),
        CreditSource(
            label = "Honda Newsroom (US) — 2004 Honda S2000 — Interior (Oct 1, 2003)",
            url = "https://hondanews.com/en-US/releases/" +
                "release-93eda47264d90c039ec7f8004c34c4ab-2004-honda-s2000-interior",
        ),
        CreditSource(
            label = "Honda Newsroom (Europe) — Honda S2000 99 (May 1, 1999)",
            url = "https://hondanews.eu/eu/en/cars/media/pressreleases/34329/honda-s2000-99",
        ),
        CreditSource(
            label = "Miki Press — ホンダ S2000 リアルオープンスポーツ開発史 sample pages, " +
                "2nd ed. (2025)",
            url = "https://www.mikipress.com/wp/wp-content/uploads/2025/03/832.pdf",
        ),
    )
}
