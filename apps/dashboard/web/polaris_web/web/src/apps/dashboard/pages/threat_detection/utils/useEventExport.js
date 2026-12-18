import { useEffect, useRef, useState } from "react";
import { saveAs } from "file-saver";
import func from "@/util/func";
import { createEventSerializer } from "./exportEvents";
import { paginateEventExport } from "./eventExportPagination";

const MAX_BUFFER_BYTES = 256 * 1024 * 1024;

export default function useEventExport() {
    const controller = useRef(null);
    const [progress, setProgress] = useState(null);
    useEffect(() => () => controller.current?.abort(), []);

    const startExport = async (format, fetchPage, fileName) => {
        if (controller.current) return;
        const current = new AbortController();
        controller.current = current;
        const { signal } = current;
        setProgress({ exported: 0 });
        let writer;
        try {
            const mime = format === "csv" ? "text/csv" : "application/json";
            const name = `${fileName}.${format}`;
            if (window.showSaveFilePicker) {
                const handle = await window.showSaveFilePicker({ suggestedName: name, types: [{ description: format.toUpperCase(), accept: { [mime]: [`.${format}`] } }] });
                signal.throwIfAborted();
                writer = await handle.createWritable();
            }
            const parts = [];
            let bytes = 0;
            const write = async text => {
                signal.throwIfAborted();
                if (writer) await writer.write(text);
                else {
                    const part = new Blob([text]);
                    bytes += part.size;
                    if (bytes > MAX_BUFFER_BYTES) throw new Error("Export exceeds 256 MB. Use Chrome or Edge for large exports, or narrow the filters.");
                    parts.push(part);
                }
            };
            const serializer = createEventSerializer(format);
            await write(serializer.start);
            func.setToast(true, false, "Export started. Keep this page open.", { content: "Cancel", onAction: () => current.abort() });
            const result = await paginateEventExport(fetchPage, events => write(serializer.page(events)), {
                signal,
                onProgress: value => setProgress(value),
            });
            await write(serializer.end);
            signal.throwIfAborted();
            if (writer) await writer.close();
            else saveAs(new Blob(parts, { type: `${mime};charset=UTF-8` }), name);
            const count = result.exported.toLocaleString();
            func.setToast(true, false, result.truncated ? `Exported ${count} events; reached the 1,000,000-event scan limit. Narrow the filters to export the remainder.` : `Exported ${count} events`);
        } catch (error) {
            if (writer) await writer.abort().catch(() => {});
            func.setToast(true, !signal.aborted && error.name !== "AbortError", signal.aborted || error.name === "AbortError" ? "Export cancelled" : error.message || "Export failed. Try again.");
        } finally {
            controller.current = null;
            setProgress(null);
        }
    };

    return { startExport, cancelExport: () => controller.current?.abort(), exporting: progress !== null, exportLabel: progress ? `Exporting ${progress.exported.toLocaleString()} events` : "More Actions" };
}
