import { Text } from '@shopify/polaris';
export function UserBubble({ children, maxWidth = '80%' }) {
    return (<div className="gw-chat-user" style={{ maxWidth }}>
      <Text as="span" variant="bodyMd">{children}</Text>
    </div>);
}
export function AiBubble({ children, maxWidth = '85%' }) {
    return (<div className="gw-chat-ai-row">
      <span className="gw-chat-avatar" aria-hidden="true">AI</span>
      <div className="gw-chat-ai" style={{ maxWidth }}>
        <Text as="span" variant="bodyMd">{children}</Text>
      </div>
    </div>);
}
