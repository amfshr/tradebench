package dev.amfshr.tradebench.marketdata.db;

import java.sql.PreparedStatement;
import java.sql.SQLException;

import dev.amfshr.tradebench.core.domain.Bar1m;
import dev.amfshr.tradebench.core.domain.OhlcPrices;

/** The one-minute bar's insert: a minute written again for the same user, source and market updates its row in place. */
public final class BarUpsert {

    public static final String SQL = """
            INSERT INTO bars_1m (user_id, source_id, instrument_id, start_utc,
                bid_o, bid_h, bid_l, bid_c, ask_o, ask_h, ask_l, ask_c, ltv)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (user_id, source_id, instrument_id, start_utc) DO UPDATE SET
                bid_o = EXCLUDED.bid_o, bid_h = EXCLUDED.bid_h,
                bid_l = EXCLUDED.bid_l, bid_c = EXCLUDED.bid_c,
                ask_o = EXCLUDED.ask_o, ask_h = EXCLUDED.ask_h,
                ask_l = EXCLUDED.ask_l, ask_c = EXCLUDED.ask_c,
                ltv = EXCLUDED.ltv""";

    private BarUpsert() {
    }

    /** Binds every parameter of {@link #SQL} on {@code statement} prepared from it. */
    public static void bind(PreparedStatement statement, short userId, short sourceId, short instrumentId, Bar1m bar)
            throws SQLException {
        statement.setShort(1, userId);
        statement.setShort(2, sourceId);
        statement.setShort(3, instrumentId);
        statement.setObject(4, Jdbc.utc(bar.startUtc()));
        setOhlc(statement, 5, bar.bid());
        setOhlc(statement, 9, bar.ask());
        if (bar.lastTradedVolume() != null) {
            statement.setLong(13, bar.lastTradedVolume());
        } else {
            statement.setNull(13, java.sql.Types.BIGINT);
        }
    }

    private static void setOhlc(PreparedStatement statement, int firstIndex, OhlcPrices prices)
            throws SQLException {
        statement.setBigDecimal(firstIndex, prices.open());
        statement.setBigDecimal(firstIndex + 1, prices.high());
        statement.setBigDecimal(firstIndex + 2, prices.low());
        statement.setBigDecimal(firstIndex + 3, prices.close());
    }
}
