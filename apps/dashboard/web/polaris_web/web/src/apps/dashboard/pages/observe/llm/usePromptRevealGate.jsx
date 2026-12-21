import { useCallback, useState } from "react";
import { Modal, Text } from "@shopify/polaris";
import func from "@/util/func";
import { canViewTraceContent, NO_ACCESS_MESSAGE } from "./LLMCellRenderers";

// Confirm before opening sensitive content. The fetch records the view in audit data.
export default function usePromptRevealGate() {
    const [pending, setPending] = useState(null);

    const requestReveal = useCallback((open) => {
        if (!canViewTraceContent()) { func.setToast(true, true, NO_ACCESS_MESSAGE); return; }
        setPending({ open });
    }, []);

    const confirm = useCallback(() => {
        if (!pending) return;
        pending.open();
        setPending(null);
    }, [pending]);

    const revealModal = (
        <Modal
            open={!!pending}
            onClose={() => setPending(null)}
            title="Show prompt content?"
            primaryAction={{ content: "Show content", onAction: confirm }}
            secondaryActions={[{ content: "Cancel", onAction: () => setPending(null) }]}
        >
            <Modal.Section>
                <Text variant="bodyMd">
                    Prompts and responses can contain sensitive data. Your email, IP address and the time of
                    this access will be recorded in audit data.
                </Text>
            </Modal.Section>
        </Modal>
    );

    return { requestReveal, revealModal };
}
