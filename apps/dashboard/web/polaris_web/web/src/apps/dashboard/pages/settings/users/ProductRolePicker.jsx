import { Box, Checkbox, Divider, HorizontalStack, Text, VerticalStack } from "@shopify/polaris"
import Dropdown from "../../../components/layouts/Dropdown"

const ProductRolePicker = ({ productScopes, roleOptions, mapping, setMapping, startingRole, disabled, idPrefix }) => (
    <VerticalStack gap="3">
        {productScopes.map((scope, index) => {
            const checked = scope.value in mapping
            return (
                <VerticalStack gap="3" key={scope.value}>
                    {index > 0 ? <Divider /> : null}
                    <HorizontalStack align="space-between" blockAlign="center" gap="4" wrap={false}>
                        <Checkbox label={scope.label} checked={checked} disabled={disabled}
                            onChange={(value) => setMapping(prev => {
                                const next = { ...prev }
                                if (value) next[scope.value] = startingRole
                                else delete next[scope.value]
                                return next
                            })} />
                        {checked ? (
                            <Box minWidth="240px">
                                <Dropdown id={`${idPrefix}-${scope.value}`} menuItems={roleOptions} initial={mapping[scope.value]}
                                    selected={(role) => setMapping(prev => ({ ...prev, [scope.value]: role }))} />
                            </Box>
                        ) : <Text color="subdued">No access</Text>}
                    </HorizontalStack>
                </VerticalStack>
            )
        })}
    </VerticalStack>
)

export default ProductRolePicker
