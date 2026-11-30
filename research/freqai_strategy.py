"""FreqAI spot reference backtest strategy. Never launched in trade mode by TurboTrader."""
import pandas as pd
from freqtrade.strategy import IStrategy

class TurboFreqAI(IStrategy):
    INTERFACE_VERSION = 3
    timeframe = "5m"
    startup_candle_count = 60
    can_short = False
    process_only_new_candles = True
    minimal_roi = {"0": 0.005}
    stoploss = -0.01
    use_exit_signal = True

    def feature_engineering_expand_all(self, dataframe, period, metadata, **kwargs):
        close = dataframe["close"]
        dataframe["%-return-period"] = close.pct_change(period)
        dataframe["%-ema-gap-period"] = close / close.ewm(span=period, adjust=False).mean() - 1
        dataframe["%-vol-period"] = close.pct_change().rolling(period).std()
        return dataframe

    def feature_engineering_expand_basic(self, dataframe, metadata, **kwargs):
        dataframe["%-r1"] = dataframe["close"].pct_change()
        dataframe["%-range"] = (dataframe["high"] - dataframe["low"]) / dataframe["close"]
        return dataframe

    def feature_engineering_standard(self, dataframe, metadata, **kwargs):
        return dataframe

    def set_freqai_targets(self, dataframe, metadata, **kwargs):
        n = self.freqai_info["feature_parameters"]["label_period_candles"]
        dataframe["&-next-return"] = dataframe["close"].shift(-n) / dataframe["close"] - 1
        return dataframe

    def populate_indicators(self, dataframe, metadata):
        return self.freqai.start(dataframe, metadata, self)

    def populate_entry_trend(self, dataframe, metadata):
        dataframe.loc[(dataframe["do_predict"] == 1) &
                      (dataframe["&-next-return"] > 0.003) &
                      (dataframe["volume"] > 0), ["enter_long","enter_tag"]] = (1,"research")
        return dataframe

    def populate_exit_trend(self, dataframe, metadata):
        dataframe.loc[(dataframe["do_predict"] == 1) &
                      (dataframe["&-next-return"] < 0), "exit_long"] = 1
        return dataframe
