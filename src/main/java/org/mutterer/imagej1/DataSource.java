package org.mutterer.imagej1;

import java.io.File;
import java.io.Serializable;

public class DataSource implements Serializable {

    private static final long serialVersionUID = 1L;

    // image file location
    private String fileDirectory = "";
    private String fileName = "";
    private String externalSource = "";

    // ImageJ dimensions: width, height, channels, slices, frames.
    private int[] dimensions;

    // coordinates of the source region selected by the viewfinder
    private double[] sourceX;
    private double[] sourceY;

    // user-provided notes
    private String notes = "";
    public final String defaultNote = "<my image notes>";

    // selected series for multi-series formats (e.g. .lif)
    private int selectedSerie;

    // selected position in stack/composite images
    private int selectedChannel = 1;
    private int selectedSlice = 1;
    private int selectedFrame = 1;
    private boolean[] activeChannels;
    private String actChs = "";
    private int compositeDisplayMode = -1;
    private String[] channelLuts;
    private double[] channelDisplayMins;
    private double[] channelDisplayMaxs;

    // calibration info
    private double pixelWidth = 1.0;
    private String calbirationUnit = "pixel";

    // transform info
    private double angle = 0.0;
    private double scaleFactor = 1.0;

    // panel label/scalebar info
    private String label = "";
    private String scalebarInfo = "";

    // display range info
    private double lowerDisplRange = -1.0;
    private double upperDisplRange = -1.0;

    // preprocessing macro captured while selecting ROI
    private String macroString = "";

    // field of view string
    private String fov = "";

    public DataSource() {
        this.sourceX = null;
        this.sourceY = null;
    }

    public int getSelectedSerie() {
        return selectedSerie;
    }

    public void setSelectedSerie(int selectedSerie) {
        this.selectedSerie = selectedSerie;
    }

    public double getLowerDisplayRange() {
        return lowerDisplRange;
    }

    public double getUpperDisplayRange() {
        return upperDisplRange;
    }

    public int getChannel() {
        return selectedChannel;
    }

    public int getSlice() {
        return selectedSlice;
    }

    public int getFrame() {
        return selectedFrame;
    }

    public boolean[] getActiveChannels() {
        return activeChannels;
    }

    public String getActChs() {
        return actChs;
    }

    public int getCompositeDisplayMode() {
        return compositeDisplayMode;
    }

    public String[] getChannelLuts() {
        return channelLuts == null ? null : channelLuts.clone();
    }

    public double[] getChannelDisplayMins() {
        return channelDisplayMins == null ? null : channelDisplayMins.clone();
    }

    public double[] getChannelDisplayMaxs() {
        return channelDisplayMaxs == null ? null : channelDisplayMaxs.clone();
    }

    public String getFileDirectory() {
        return fileDirectory;
    }

    public String getFileName() {
        return fileName;
    }

    public int[] getDimensions() {
        return dimensions == null ? null : dimensions.clone();
    }

    public void setDimensions(int[] dimensions) {
        this.dimensions = dimensions == null ? null : dimensions.clone();
    }

    public double[] getSourceX() {
        return sourceX;
    }

    public double[] getSourceY() {
        return sourceY;
    }

    public double getPixelWidth() {
        return pixelWidth;
    }

    public String getUnit() {
        return calbirationUnit;
    }

    public String getNotes() {
        return notes;
    }

    public String getMacro() {
        return macroString;
    }

    public void setCoords(double[] sourceX, double[] sourceY) {
        this.sourceX = sourceX;
        this.sourceY = sourceY;
    }

    public void setFileDirectory(String filePath) {
        if (filePath == null || filePath.trim().isEmpty()) {
            this.fileDirectory = "";
            return;
        }
        String normalized = filePath;
        if (!normalized.endsWith(File.separator)) {
            normalized += File.separator;
        }
        this.fileDirectory = normalized;
    }

    public void setFileName(String fileName) {
        this.fileName = fileName == null ? "" : fileName;
    }

    public void setNotes(String text) {
        notes = text == null ? "" : text;
    }

    public void setPixelCalibration(double pixelSize, String unit) {
        this.calbirationUnit = unit == null ? "pixel" : unit;
        pixelWidth = pixelSize;
    }

    public void setMacro(String macro) {
        macroString = macro == null ? "" : macro;
    }

    public void setSlice(int currentSlice) {
        selectedSlice = currentSlice;
    }

    public void setFrame(int currentFrame) {
        selectedFrame = currentFrame;
    }

    public void setChannel(int currentChannel) {
        selectedChannel = currentChannel;
    }

    public void setActiveChannels(boolean[] channels) {
        activeChannels = channels == null ? null : channels.clone();
    }

    public void setActChs(String channels) {
        actChs = channels == null ? "" : channels;
    }

    public void setCompositeDisplayState(int mode, String[] luts, double[] mins, double[] maxs) {
        compositeDisplayMode = mode;
        channelLuts = luts == null ? null : luts.clone();
        channelDisplayMins = mins == null ? null : mins.clone();
        channelDisplayMaxs = maxs == null ? null : maxs.clone();
    }

    public void setDisplayRange(double lowerRange, double upperRange) {
        lowerDisplRange = lowerRange;
        upperDisplRange = upperRange;
    }

    public void setLabel(String label) {
        this.label = label == null ? "" : label;
    }

    public void setScalebarLength(double l) {
        if (l <= 0) {
            scalebarInfo = "";
        } else {
            scalebarInfo = l + " " + calbirationUnit;
        }
    }

    public String createLog() {
        String s = "";
        s += "Panel: " + ("".equals(label) ? "Untitled" : label) + "\n";
        s += "Image Datasource: " + fileName + "\n";
        if (sourceX != null && sourceY != null && sourceX.length >= 4 && sourceY.length >= 4) {
            s += "Source rect: ["
                    + "(" + (int) sourceX[0] + "," + (int) sourceY[0] + ")"
                    + ",(" + (int) sourceX[1] + "," + (int) sourceY[1] + ")"
                    + ",(" + (int) sourceX[2] + "," + (int) sourceY[2] + ")"
                    + ",(" + (int) sourceX[3] + "," + (int) sourceY[3] + ")]\n";
        }
        s += "External Datasource: " + ("".equals(externalSource) ? "none" : externalSource) + "\n";
        s += "Original folder: " + fileDirectory + "\n";
        s += "Display range:\t[" + lowerDisplRange + "-" + upperDisplRange + "]\n";
        s += "Current [Slice,Frame,Channel]:\t[" + selectedSlice + "," + selectedFrame + "," + selectedChannel + "]\n";
        s += "Active Channels:\t[" + actChs + "]\n";
        s += "User notes:\n";
        s += ("".equals(notes) ? "" : (notes + "\n"));
        s += "Scale bar: " + (scalebarInfo == null ? "Undefined" : scalebarInfo) + "\n";
        s += "Field of view: " + fov + " " + calbirationUnit + "\n";
        s += "Preprocessing:\n";
        s += macroString + "\n";
        s += "-------------------------\n";
        return s;
    }

    @Override
    public DataSource clone() {
        DataSource newDS = new DataSource();
        newDS.fileDirectory = this.fileDirectory;
        newDS.fileName = this.fileName;
        newDS.externalSource = this.externalSource;
        newDS.dimensions = this.dimensions == null ? null : this.dimensions.clone();

        newDS.sourceX = (sourceX == null) ? null : this.sourceX.clone();
        newDS.sourceY = (sourceY == null) ? null : this.sourceY.clone();

        newDS.notes = this.notes;

        newDS.selectedChannel = this.selectedChannel;
        newDS.selectedSlice = this.selectedSlice;
        newDS.selectedFrame = this.selectedFrame;
        newDS.selectedSerie = this.selectedSerie;

        newDS.activeChannels = this.activeChannels == null ? null : this.activeChannels.clone();
        newDS.actChs = this.actChs;
        newDS.compositeDisplayMode = this.compositeDisplayMode;
        newDS.channelLuts = this.channelLuts == null ? null : this.channelLuts.clone();
        newDS.channelDisplayMins = this.channelDisplayMins == null ? null : this.channelDisplayMins.clone();
        newDS.channelDisplayMaxs = this.channelDisplayMaxs == null ? null : this.channelDisplayMaxs.clone();

        newDS.angle = this.angle;
        newDS.scaleFactor = this.scaleFactor;

        newDS.pixelWidth = this.pixelWidth;
        newDS.calbirationUnit = this.calbirationUnit;
        newDS.fov = this.fov;

        newDS.label = this.label;
        newDS.scalebarInfo = this.scalebarInfo;
        newDS.lowerDisplRange = this.lowerDisplRange;
        newDS.upperDisplRange = this.upperDisplRange;
        newDS.macroString = this.macroString;

        return newDS;
    }

    public void setExternalSource(String source) {
        this.externalSource = source == null ? "" : source;
    }

    public String getExternalSource() {
        return this.externalSource;
    }

    public double getAngle() {
        return angle;
    }

    public void setAngle(double angle) {
        this.angle = angle;
    }

    public double getScaleFactor() {
        return scaleFactor;
    }

    public void setScaleFactor(double scaleFactor) {
        this.scaleFactor = scaleFactor;
    }

    public String getFov() {
        return fov;
    }

    public void setFov(String fov) {
        this.fov = fov == null ? "" : fov;
    }

    public String getLabel() {
        return label;
    }

    public String getScalebarInfo() {
        return scalebarInfo;
    }

    public double[] getDisplayRange() {
        return new double[] { lowerDisplRange, upperDisplRange };
    }

    public String getFilePath() {
        if (fileDirectory == null || fileDirectory.isEmpty()) {
            return fileName;
        }
        return fileDirectory + fileName;
    }
}
