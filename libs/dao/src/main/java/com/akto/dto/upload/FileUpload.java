package com.akto.dto.upload;

import org.bson.codecs.pojo.annotations.BsonId;
import org.bson.types.ObjectId;


public class FileUpload {

    public FileUpload() {
    }

    public FileUpload(UploadType uploadType, UploadStatus uploadStatus) {
        this.uploadType = uploadType;
        this.uploadStatus = uploadStatus;
        this.ingestionComplete = false;
    }
    @BsonId
    private ObjectId id;

    private UploadStatus uploadStatus;

    public enum UploadStatus{
        IN_PROGRESS,
        SUCCEEDED,
        FAILED
    }

    private UploadType uploadType;

    public enum UploadType{
        POSTMAN_WORKSPACE,
        POSTMAN_FILE,
        POSTMAN_COLLECTION,
        SWAGGER_FILE,
        AGENT_URL,
        AGENT_URL_TEST,
    }

    protected boolean ingestionComplete;

    protected String fatalError;

    protected int count;

    private boolean markedForDeletion;

    private String sampleMessage;

    private String warning;

    public ObjectId getId() {
        return id;
    }

    public void setId(ObjectId id) {
        this.id = id;
    }

    public UploadStatus getUploadStatus() {
        return uploadStatus;
    }

    public void setUploadStatus(UploadStatus uploadStatus) {
        this.uploadStatus = uploadStatus;
    }

    public UploadType getUploadType() {
        return uploadType;
    }

    public void setUploadType(UploadType uploadType) {
        this.uploadType = uploadType;
    }


    public String getFatalError() {
        return fatalError;
    }

    public void setFatalError(String fatalError) {
        this.fatalError = fatalError;
    }


    public boolean getIngestionComplete() {
        return ingestionComplete;
    }

    public void setIngestionComplete(boolean ingestionComplete) {
        this.ingestionComplete = ingestionComplete;
    }

    public int getCount() {
        return count;
    }

    public void setCount(int count) {
        this.count = count;
    }

    public boolean getMarkedForDeletion() {
        return markedForDeletion;
    }

    public void setMarkedForDeletion(boolean markedForDeletion) {
        this.markedForDeletion = markedForDeletion;
    }

    public String getSampleMessage() {
        return sampleMessage;
    }

    public void setSampleMessage(String sampleMessage) {
        this.sampleMessage = sampleMessage;
    }

    public String getWarning() {
        return warning;
    }

    public void setWarning(String warning) {
        this.warning = warning;
    }
}
