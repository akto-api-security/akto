import { DOCS_URL_CURSOR } from "../constants/aiAgentConnectorConstants";
import BannerComponent from "./shared/BannerComponent";

const CursorHook = () => {
    return (
        <BannerComponent
            title="Setup Cursor Hook"
            content="Cursor Hook provides IDE-level protection by monitoring and securing AI-powered code completions in real-time."
            docsUrl={DOCS_URL_CURSOR}
        />
    );
};

export default CursorHook;
