package org.figspace;

import ij.ImagePlus;
import ij.process.ByteProcessor;
import java.util.Arrays;

/** Checks that another render can initialize and adjust its crop independently. */
public class ViewFinderIsolationTest {
    public static void main(String[] args) {
        ImagePlus image = new ImagePlus("first", new ByteProcessor(100, 80));
        ViewFinder first = new ViewFinder(50, 50, true);
        first.init(image);
        double[] x = { 10, 10, 30, 30 };
        double[] y = { 20, 40, 40, 20 };
        first.setCoords(x.clone(), y.clone());

        ViewFinder second = new ViewFinder(80, 40, true);
        second.init(new ImagePlus("second", new ByteProcessor(50, 40)));
        second.setCoords(new double[] { 2, 2, 20, 20 }, new double[] { 3, 12, 12, 3 });

        if (!Arrays.equals(first.getXVals(), x) || !Arrays.equals(first.getYVals(), y)) {
            throw new AssertionError("Another viewfinder changed the first crop");
        }
        System.out.println("Viewfinder crop isolation passed");
    }
}
