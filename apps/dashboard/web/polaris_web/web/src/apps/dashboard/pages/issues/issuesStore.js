import {create} from "zustand"
import {devtools} from "zustand/middleware"
import { devtoolsOptions } from "@/apps/main/devtoolsConfig"

const issuesStore = (set)=>({
    // jira issue fields state 
    createJiraIssueFieldMetaData: {},
    setCreateJiraIssueFieldMetaData: (createJiraIssueFieldMetaData) => set({ createJiraIssueFieldMetaData: createJiraIssueFieldMetaData }),
    displayJiraIssueFieldValues: {},
    setDisplayJiraIssueFieldValues: (displayJiraIssueFieldValues) => set({ displayJiraIssueFieldValues: displayJiraIssueFieldValues }),
    updateDisplayJiraIssueFieldValues: (fieldId, value) =>
        set((state) => ({
            displayJiraIssueFieldValues: {
                ...state.displayJiraIssueFieldValues,
                [fieldId]: value
            }
        })),
    
    // azure boards work item fields state
    createABWorkItemFieldMetaData: {},
    setCreateABWorkItemFieldMetaData: (createABWorkItemFieldMetaData) => set({ createABWorkItemFieldMetaData: createABWorkItemFieldMetaData }),
    displayABWorkItemFieldValues: {},
    setDisplayABWorkItemFieldValues: (displayABWorkItemFieldValues) => set({ displayABWorkItemFieldValues: displayABWorkItemFieldValues }),
    updateDisplayABWorkItemFieldValues: (fieldReferenceName, value) =>
        set((state) => ({
            displayABWorkItemFieldValues: {
                ...state.displayABWorkItemFieldValues,
                [fieldReferenceName]: value
            }
        })),
    resetStore: () => {
        set({
            createJiraIssueFieldMetaData: {},
            displayJiraIssueFieldValues: {}, 
            
            createABWorkItemFieldMetaData: {},
            displayABWorkItemFieldValues: {},
        })
    },  
})

// Keep fields in memory. Metadata across projects can exceed the sessionStorage quota.
const IssuesStore = create(devtools(issuesStore, devtoolsOptions("IssuesStore")))
export default IssuesStore

