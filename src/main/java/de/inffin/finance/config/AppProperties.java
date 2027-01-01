package de.inffin.finance.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "inffin")
public class AppProperties {
    private String workdir = ".";
    private String inputDir = "Input";
    private String sortedDir = "Sorted";
    private String convertedDir = "Converted";
    private String interpretedDir = "Interpreted";
    private int scanIntervalSeconds = 30;
    private String ollamaEndpoint = "http://localhost:11434";
    private String ollamaModel = "qwen2.5:7b-instruct";
    private String ollamaKeepAlive = "10m";
    private int ollamaNumPredict = 400;
    private int ollamaNumPredictExtraction = 1200;
    private double ollamaTemperature = 0.1;
    private int ollamaTimeoutSeconds = 120;
    private boolean demoMode = false;

    public String getWorkdir() { return workdir; }
    public void setWorkdir(String workdir) { this.workdir = workdir; }
    public String getInputDir() { return inputDir; }
    public void setInputDir(String inputDir) { this.inputDir = inputDir; }
    public String getSortedDir() { return sortedDir; }
    public void setSortedDir(String sortedDir) { this.sortedDir = sortedDir; }
    public String getConvertedDir() { return convertedDir; }
    public void setConvertedDir(String convertedDir) { this.convertedDir = convertedDir; }
    public String getInterpretedDir() { return interpretedDir; }
    public void setInterpretedDir(String interpretedDir) { this.interpretedDir = interpretedDir; }
    public int getScanIntervalSeconds() { return scanIntervalSeconds; }
    public void setScanIntervalSeconds(int scanIntervalSeconds) { this.scanIntervalSeconds = scanIntervalSeconds; }
    public String getOllamaEndpoint() { return ollamaEndpoint; }
    public void setOllamaEndpoint(String ollamaEndpoint) { this.ollamaEndpoint = ollamaEndpoint; }
    public String getOllamaModel() { return ollamaModel; }
    public void setOllamaModel(String ollamaModel) { this.ollamaModel = ollamaModel; }
    public String getOllamaKeepAlive() { return ollamaKeepAlive; }
    public void setOllamaKeepAlive(String ollamaKeepAlive) { this.ollamaKeepAlive = ollamaKeepAlive; }
    public int getOllamaNumPredict() { return ollamaNumPredict; }
    public void setOllamaNumPredict(int ollamaNumPredict) { this.ollamaNumPredict = ollamaNumPredict; }
    public int getOllamaNumPredictExtraction() { return ollamaNumPredictExtraction; }
    public void setOllamaNumPredictExtraction(int ollamaNumPredictExtraction) { this.ollamaNumPredictExtraction = ollamaNumPredictExtraction; }
    public double getOllamaTemperature() { return ollamaTemperature; }
    public void setOllamaTemperature(double ollamaTemperature) { this.ollamaTemperature = ollamaTemperature; }
    public int getOllamaTimeoutSeconds() { return ollamaTimeoutSeconds; }
    public void setOllamaTimeoutSeconds(int ollamaTimeoutSeconds) { this.ollamaTimeoutSeconds = ollamaTimeoutSeconds; }
    public boolean isDemoMode() { return demoMode; }
    public void setDemoMode(boolean demoMode) { this.demoMode = demoMode; }
}
