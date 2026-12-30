package com.swp.starfall.scene.player;

import java.io.InputStream;

/** 样式资源来源抽象：assets 内置样式或 files/styles 下的外部样式包。 */
public interface SceneSource {
    InputStream open(String path) throws Exception;
}
