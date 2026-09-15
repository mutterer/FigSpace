// Fig_Space sample layout (dimensions are in millimetres).

className = "org.mutterer.imagej1.Fig_Space_";
imageDirectory = "/Users/jmutterer/Downloads/figurej_demo_images/";

panelA = call(className + ".createPanel", "0", "0", "60", "40");
panelB = call(className + ".createPanel", "62", "0", "38", "40");
panelC = call(className + ".createPanel", "0", "42", "32", "30");
panelD = call(className + ".createPanel", "34", "42", "32", "30");
panelE = call(className + ".createPanel", "68", "42", "32", "30");

panels = newArray(panelA, panelB, panelC, panelD, panelE);
labels = newArray("A", "B", "C", "D", "E");
setForegroundColor(255, 255, 0);
fontResult = call(className + ".setLabelFont", "SansSerif", "12", "plain");
for (i = 0; i < panels.length; i++)
    labelResult = call(className + ".setPanelLabel", panels[i], labels[i]);

directoryEntries = getFileList(imageDirectory);
imageCount = 0;
for (i = 0; i < directoryEntries.length; i++) {
    if (isImageFile(directoryEntries[i]))
        imageCount++;
}

if (imageCount == 0)
    exit("No images found in " + imageDirectory);

images = newArray(imageCount);
index = 0;
for (i = 0; i < directoryEntries.length; i++) {
    if (isImageFile(directoryEntries[i])) {
        images[index] = imageDirectory + directoryEntries[i];
        index++;
    }
}

// Shuffle so each run selects a different set of demo images.
for (i = images.length - 1; i > 0; i--) {
    j = floor(random() * (i + 1));
    temporary = images[i];
    images[i] = images[j];
    images[j] = temporary;
}

for (i = 0; i < panels.length; i++)
    assignResult = call(className + ".assignImage", panels[i], images[i % images.length]);

resetResult = call(className + ".resetView");
panelIds = call(className + ".getPanelIds");
print("Created Fig_Space panels: " + panelIds);

function isImageFile(filename) {
    name = toLowerCase(filename);
    return endsWith(name, ".tif") || endsWith(name, ".tiff")
        || endsWith(name, ".jpg") || endsWith(name, ".jpeg")
        || endsWith(name, ".png") || endsWith(name, ".gif")
        || endsWith(name, ".bmp") || endsWith(name, ".lsm")
        || endsWith(name, ".czi") || endsWith(name, ".zvi")
        || endsWith(name, ".lif");
}
