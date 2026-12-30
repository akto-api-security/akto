import { Banner } from '@shopify/polaris';

export default function LoadErrorBanner({ message, onRetry }) {
    return (
        <Banner
            status="critical"
            title={message}
            action={onRetry ? { content: 'Retry', onAction: onRetry } : undefined}
        />
    );
}
