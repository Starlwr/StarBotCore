package com.starlwr.bot.core.log;

import ch.qos.logback.core.PropertyDefinerBase;

/**
 * StarBot 进程号属性定义器
 */
public class StarBotProcessIdPropertyDefiner extends PropertyDefinerBase {
    @Override
    public String getPropertyValue() {
        return System.getProperty("PID", Long.toString(ProcessHandle.current().pid()));
    }
}
