import { Checkbox } from "@shopify/polaris";

const UserIntentSetting = ({ storeRawPrompt, setStoreRawPrompt }) => (
    <Checkbox
        label="Store prompt for user intent"
        helpText="The first prompt is cached per session to identify the intent."
        checked={!!storeRawPrompt}
        onChange={setStoreRawPrompt}
    />
);

export default UserIntentSetting;
