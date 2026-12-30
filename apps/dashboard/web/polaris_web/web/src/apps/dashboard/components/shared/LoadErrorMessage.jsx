import { Button, Text } from '@shopify/polaris';

export default function LoadErrorMessage({ message, onRetry }) {
    return (
        <div role="alert">
            <Text as="span" color="subdued">{message}</Text>
            {onRetry && <> <Button plain onClick={onRetry}>Retry</Button></>}
        </div>
    );
}
