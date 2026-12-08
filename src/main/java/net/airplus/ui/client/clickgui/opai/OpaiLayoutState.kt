package net.airplus.ui.client.clickgui.opai

/**
 * Opai ClickGUI 分类列位置状态（应需求不再持久化）：
 * 列位置不读不写 opai-layout.json，每次打开 GUI 都回到默认布局。
 * 保留原 API（loadColumn / saveColumns），调用方无感知。
 */
object OpaiLayoutState {

    /** 不再读取布局文件，始终返回默认位置。 */
    fun loadColumn(id: String, defaultX: Float, defaultY: Float): Pair<Float, Float> =
        defaultX to defaultY

    /** 不再保存布局文件。 */
    fun saveColumns(states: Map<String, Pair<Float, Float>>) {
        // no-op：Opai 布局不持久化
    }
}
