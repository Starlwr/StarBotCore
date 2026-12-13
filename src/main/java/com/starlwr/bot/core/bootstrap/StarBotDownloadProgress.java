package com.starlwr.bot.core.bootstrap;

import com.starlwr.bot.core.console.StarBotTerminalSupport;
import org.jline.terminal.Size;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;
import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStringBuilder;
import org.jline.utils.AttributedStyle;
import org.jline.utils.InfoCmp.Capability;

import java.io.IOException;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 依赖下载进度
 */
public class StarBotDownloadProgress implements AutoCloseable {
    /**
     * 文件进度已下载部分的样式
     */
    private static final AttributedStyle YELLOW = AttributedStyle.DEFAULT.foreground(AttributedStyle.BLACK).background(AttributedStyle.YELLOW);

    /**
     * 总进度已下载部分的样式
     */
    private static final AttributedStyle LIGHT_BLUE = AttributedStyle.DEFAULT.foreground(AttributedStyle.BLACK).background(148, 210, 255);

    /**
     * 待下载部分的样式
     */
    private static final AttributedStyle WHITE = AttributedStyle.DEFAULT.foreground(AttributedStyle.BLACK).background(AttributedStyle.WHITE);

    /**
     * 控制台输出流
     */
    private final PrintStream output = System.out;

    /**
     * 系统终端
     */
    private final Terminal terminal;

    /**
     * 定时刷新任务
     */
    private final ScheduledExecutorService refresher;

    /**
     * 当前下载进度映射
     */
    private final Map<StarBotLibrary, Transfer> transfers = new LinkedHashMap<>();

    /**
     * 下载阶段
     */
    private final String stage;

    /**
     * 待下载文件总数
     */
    private final int total;

    /**
     * 已下载文件数
     */
    private int completed;

    /**
     * 上次刷新时的终端尺寸
     */
    private Size renderedSize;

    /**
     * 已显示的进度行列表
     */
    private List<AttributedString> renderedLines = List.of();

    /**
     * 是否已关闭
     */
    private boolean closed;

    /**
     * 文件下载进度
     */
    private static class Transfer {
        /**
         * 已写入字节数
         */
        private long bytes;

        /**
         * 文件总字节数
         */
        private long length = -1;
    }

    public StarBotDownloadProgress(String stage, int total) {
        this.stage = stage;
        this.total = total;
        output.printf("正在下载%s%s（%d 个文件）%n", "StarBot 核心依赖".equals(stage) ? " " : "", stage, total);
        terminal = openTerminal();
        refresher = terminal == null ? null : Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "StarBot Download Progress");
            thread.setDaemon(true);
            return thread;
        });
        if (refresher != null) {
            refresher.scheduleWithFixedDelay(this::render, 0, 125, TimeUnit.MILLISECONDS);
        }
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (refresher != null) {
            refresher.shutdown();
            Size size = terminal.getSize();
            if (size.getRows() > 0) {
                draw(size, List.of());
            }
            try {
                terminal.close();
            } catch (IOException ignored) {
            }
        }
        output.printf("已下载 %d/%d 个 %s%n", completed, total, stage);
    }

    /**
     * 开始跟踪依赖下载进度
     * @param library 依赖
     */
    public synchronized void start(StarBotLibrary library) {
        if (closed) {
            return;
        }
        if (terminal != null) {
            transfers.put(library, new Transfer());
        } else {
            output.printf("%s %d/%d 正在下载 %s%n", stage, completed, total, library.getFileName());
        }
    }

    /**
     * 更新依赖下载进度
     * @param library 依赖
     * @param bytes 已写入字节数
     * @param length 总字节数
     */
    public synchronized void update(StarBotLibrary library, long bytes, long length) {
        Transfer transfer = transfers.get(library);
        if (closed || transfer == null) {
            return;
        }
        transfer.bytes = bytes;
        transfer.length = length;
    }

    /**
     * 将通过校验的依赖计入已完成数量
     * @param library 依赖
     */
    public synchronized void complete(StarBotLibrary library) {
        if (closed) {
            return;
        }
        completed++;
        transfers.remove(library);
        if (terminal == null) {
            output.printf("%s %d/%d 已下载 %s%n", stage, completed, total, library.getFileName());
        }
    }

    /**
     * 记录依赖下载失败
     * @param library 依赖
     * @param repository 仓库地址
     * @param cause 失败原因
     */
    public synchronized void failure(StarBotLibrary library, String repository, Exception cause) {
        if (closed) {
            return;
        }
        output.printf("%s %s 下载失败（%s）：%s%n", stage, library.getFileName(), repository, cause.getMessage());
        if (terminal != null) {
            transfers.put(library, new Transfer());
        }
    }

    /**
     * 移除未能完成下载的依赖
     * @param library 依赖
     */
    public synchronized void discard(StarBotLibrary library) {
        if (!closed) {
            transfers.remove(library);
        }
    }

    /**
     * 打开支持底部状态栏的系统终端
     * @return 系统终端
     */
    private Terminal openTerminal() {
        if (!StarBotTerminalSupport.isInteractive() || "never".equalsIgnoreCase(System.getProperty("spring.output.ansi.enabled"))) {
            return null;
        }

        // 打开仅用于显示进度的系统终端
        TerminalBuilder builder = TerminalBuilder.builder()
                .name("StarBot Downloads")
                .system(true)
                .paused(true)
                .systemOutput(TerminalBuilder.SystemOutput.SysOut)
                .dumb(false);
        if (StarBotTerminalSupport.isWindows()) {
            builder.type("windows-vtp");
        }

        // 检查终端尺寸和绘制进度条所需的能力
        try {
            Terminal candidate = builder.build();
            Size size = candidate.getSize();
            if (size.getColumns() > 1 && size.getRows() > 2
                    && candidate.getStringCapability(Capability.change_scroll_region) != null
                    && candidate.getStringCapability(Capability.cursor_address) != null
                    && candidate.getStringCapability(Capability.cursor_up) != null
                    && candidate.getStringCapability(Capability.clr_eol) != null
                    && candidate.getStringCapability(Capability.save_cursor) != null
                    && candidate.getStringCapability(Capability.restore_cursor) != null) {
                return candidate;
            }
            candidate.close();
        } catch (IOException | RuntimeException | LinkageError ignored) {
        }
        return null;
    }

    /**
     * 在终端窗口底部刷新当前阶段的状态栏
     */
    private synchronized void render() {
        if (closed) {
            return;
        }

        // 根据当前窗口尺寸调整状态栏，为日志保留两行并预留最后一列
        Size terminalSize = terminal.getSize();
        int columns = terminalSize.getColumns() - 1;
        if (columns <= 0 || terminalSize.getRows() <= 0) {
            return;
        }
        int rows = Math.max(0, terminalSize.getRows() - 2);
        if (rows == 0) {
            draw(terminalSize, List.of());
            return;
        }

        // 在文件进度上方显示本阶段的总进度
        List<AttributedString> lines = new ArrayList<>(Math.min(transfers.size() + 1, rows));
        lines.add(renderTotal(columns));
        for (Map.Entry<StarBotLibrary, Transfer> entry : transfers.entrySet()) {
            if (lines.size() == rows) {
                break;
            }
            lines.add(renderTransfer(columns - 1, entry.getKey().getFileName(), entry.getValue()));
        }
        draw(terminalSize, lines);
    }

    /**
     * 根据已完成文件和正在下载的文件生成总进度行
     * @param columns 进度条列数
     * @return 总进度状态行
     */
    private AttributedString renderTotal(int columns) {
        double finished = completed + transfers.values().stream()
                .filter(transfer -> transfer.length > 0)
                .mapToDouble(transfer -> (double) transfer.bytes / transfer.length)
                .sum();
        double ratio = completed == total ? 1 : Math.min(0.99, finished / total);
        AttributedString label = new AttributedString(" 下载" + ("StarBot 核心依赖".equals(stage) ? " " : "") + stage + "  ", LIGHT_BLUE)
                .columnSubSequence(terminal, 0, columns);
        int width = columns - label.columnLength(terminal);
        String line = String.format(Locale.ROOT, "%d/%d  %3d%%", completed, total, (int) (ratio * 100));
        line = line.length() > width ? line.substring(0, width) : line + " ".repeat(width - line.length());
        return renderBar(label, line, ratio, LIGHT_BLUE);
    }

    /**
     * 预留底部状态栏并逐行绘制进度
     * @param size 当前终端尺寸
     * @param lines 进度行列表
     */
    private void draw(Size size, List<AttributedString> lines) {
        boolean resized = !size.equals(renderedSize);
        boolean layoutChanged = resized || lines.size() != renderedLines.size();
        if (!layoutChanged && lines.equals(renderedLines)) {
            return;
        }

        terminal.beginSynchronizedUpdate();
        try {
            if (layoutChanged) {
                resizeStatus(size.getRows(), lines.size());
            }

            // 根据行坐标刷新变动的进度
            terminal.puts(Capability.save_cursor);
            int firstRow = size.getRows() - lines.size();
            for (int i = 0; i < lines.size(); i++) {
                AttributedString line = lines.get(i);
                if (layoutChanged || !line.equals(renderedLines.get(i))) {
                    terminal.puts(Capability.cursor_address, firstRow + i, 0);
                    terminal.puts(Capability.clr_eol);
                    terminal.writer().print(line.toAnsi(terminal));
                }
            }
            terminal.puts(Capability.restore_cursor);
        } finally {
            terminal.endSynchronizedUpdate();
            terminal.flush();
        }
        renderedSize = size;
        renderedLines = lines;
    }

    /**
     * 清理原进度行并调整日志滚动区域
     * @param rows 当前终端行数
     * @param visibleRows 当前进度行数
     */
    private void resizeStatus(int rows, int visibleRows) {
        // 清理终端缩放前后的进度行位置
        terminal.puts(Capability.save_cursor);
        if (!renderedLines.isEmpty()) {
            int previousBottom = Math.min(rows, renderedSize.getRows());
            int firstRow = Math.max(0, previousBottom - renderedLines.size());
            for (int row = firstRow; row < previousBottom; row++) {
                terminal.puts(Capability.cursor_address, row, 0);
                terminal.puts(Capability.clr_eol);
            }
            firstRow = Math.max(previousBottom, rows - renderedLines.size());
            for (int row = firstRow; row < rows; row++) {
                terminal.puts(Capability.cursor_address, row, 0);
                terminal.puts(Capability.clr_eol);
            }
        }
        terminal.puts(Capability.change_scroll_region, 0, rows - 1);
        terminal.puts(Capability.restore_cursor);

        // 从日志光标处腾出进度行，仅在窗口空间不足时滚动内容
        if (visibleRows > 0) {
            terminal.writer().print("\r\n".repeat(visibleRows));
            for (int i = 0; i < visibleRows; i++) {
                terminal.puts(Capability.cursor_up);
            }
            terminal.puts(Capability.save_cursor);
            terminal.puts(Capability.change_scroll_region, 0, rows - visibleRows - 1);
            terminal.puts(Capability.restore_cursor);
        }
    }

    /**
     * 根据文件下载进度生成状态行
     * @param width 文件进度可用列数
     * @param fileName 文件名
     * @param transfer 文件下载进度
     * @return 文件进度状态行
     */
    private AttributedString renderTransfer(int width, String fileName, Transfer transfer) {
        // 根据文件长度计算下载进度和字节数
        double ratio = transfer.length > 0 ? (double) transfer.bytes / transfer.length : 0;
        String size = formatSize(transfer.bytes);
        String percentage = "";
        if (transfer.length > 0) {
            size += " / " + formatSize(transfer.length);
            percentage = String.format(Locale.ROOT, "  %3.0f%%", ratio * 100);
        }
        String details = "  " + size + percentage + " ";
        if (details.length() + 7 > width) {
            details = percentage;
        }
        if (details.length() >= width) {
            details = "";
        }

        // 根据可用列数缩短文件名，保留可辨认的尾部
        int available = width - details.length();
        if (fileName.length() > available) {
            if (available < 7) {
                fileName = fileName.substring(0, available);
            } else {
                int tail = (available - 3) / 2;
                fileName = fileName.substring(0, available - 3 - tail) + "..." + fileName.substring(fileName.length() - tail);
            }
        }
        String line = fileName + " ".repeat(available - fileName.length()) + details;

        return renderBar(new AttributedString(" ", YELLOW), line, ratio, YELLOW);
    }

    /**
     * 根据下载比例填充进度条颜色
     * @param label 进度行前缀
     * @param line 进度条内容
     * @param ratio 已下载比例
     * @param style 已下载部分的样式
     * @return 进度状态行
     */
    private AttributedString renderBar(AttributedString label, String line, double ratio, AttributedStyle style) {
        int filled = (int) (line.length() * ratio);
        return new AttributedStringBuilder()
                .append(label)
                .append(line.substring(0, filled), style)
                .append(line.substring(filled), WHITE)
                .toAttributedString();
    }

    /**
     * 格式化文件大小
     * @param bytes 字节数
     * @return 文件大小
     */
    private String formatSize(long bytes) {
        return bytes < 1024 * 1024 ? String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0) : String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024));
    }
}
