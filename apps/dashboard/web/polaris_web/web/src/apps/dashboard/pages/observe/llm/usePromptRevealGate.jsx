import { useCallback, useState } from "react";
import { Modal, Text } from "@shopify/polaris";
import func from "@/util/func";
import { NO_ACCESS_MESSAGE } from "./LLMCellRenderers";

// Prompt content is admin-only, and an admin confirms each time that opening it is recorded in
// audit data. `requestReveal(open)` runs `open` after that confirmation (and refuses non-admins);
// render `revealModal` once in the page. Opening is what fetches the content, so the audit entry
// is written by that fetch.
export default function usePromptRevealGate() {
    const [pending, setPending] = useState(null);

    const requestReveal = useCallback((open) => {
        if (!func.isUserAdmin()) { func.setToast(true, true, NO_ACCESS_MESSAGE); return; }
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
