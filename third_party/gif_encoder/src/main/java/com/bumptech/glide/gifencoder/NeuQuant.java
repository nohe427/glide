package com.bumptech.glide.gifencoder;

/*
 * NeuQuant Neural-Net Quantization Algorithm
 * ------------------------------------------
 *
 * Copyright (c) 1994 Anthony Dekker
 *
 * NEUQUANT Neural-Net quantization algorithm by Anthony Dekker, 1994. See
 * "Kohonen neural networks for optimal colour quantization" in "Network:
 * Computation in Neural Systems" Vol. 5 (1994) pp 351-367. for a discussion of
 * the algorithm.
 *
 * Any party obtaining a copy of these files from the author, directly or
 * indirectly, is granted, free of charge, a full and unrestricted irrevocable,
 * world-wide, paid up, royalty-free, nonexclusive right and license to deal in
 * this software and documentation files (the "Software"), including without
 * limitation the rights to use, copy, modify, merge, publish, distribute,
 * sublicense, and/or sell copies of the Software, and to permit persons who
 * receive copies from any such party to do so, with the only requirement being
 * that this copyright notice remain intact.
 */

// Ported to Java 12/00 K Weiner
// Modified to operate directly on ARGB pixel arrays and reuse internal state across frames.
class NeuQuant {

    protected static final int netsize = 256; /* number of colours used */

    /* four primes near 500 - assume no image has a pixel count so large */
    /* that it is divisible by all four primes */
    protected static final int prime1 = 499;

    protected static final int prime2 = 491;

    protected static final int prime3 = 487;

    protected static final int prime4 = 503;

    private static final int minPixelCount = prime4; /* minimum pixel count for sampling */

    /*
     * Network Definitions -------------------
     */

    protected static final int maxnetpos = (netsize - 1);

    protected static final int netbiasshift = 4; /* bias for colour values */

    protected static final int ncycles = 100; /* no. of learning cycles */

    /* defs for freq and bias */
    protected static final int intbiasshift = 16; /* bias for fractions */

    protected static final int intbias = (((int) 1) << intbiasshift);

    protected static final int gammashift = 10; /* gamma = 1024 */

    protected static final int gamma = (((int) 1) << gammashift);

    protected static final int betashift = 10;

    protected static final int beta = (intbias >> betashift); /* beta = 1/1024 */

    protected static final int betagamma = (intbias << (gammashift - betashift));

    /* defs for decreasing radius factor */
    protected static final int initrad = (netsize >> 3); /*
                                                          * for 256 cols, radius
                                                          * starts
                                                          */

    protected static final int radiusbiasshift = 6; /* at 32.0 biased by 6 bits */

    protected static final int radiusbias = (((int) 1) << radiusbiasshift);

    protected static final int initradius = (initrad * radiusbias); /*
                                                                     * and
                                                                     * decreases
                                                                     * by a
                                                                     */

    protected static final int radiusdec = 30; /* factor of 1/30 each cycle */

    /* defs for decreasing alpha factor */
    protected static final int alphabiasshift = 10; /* alpha starts at 1.0 */

    protected static final int initalpha = (((int) 1) << alphabiasshift);

    /* radbias and alpharadbias used for radpower calculation */
    protected static final int radbiasshift = 8;

    protected static final int radbias = (((int) 1) << radbiasshift);

    protected static final int alpharadbshift = (alphabiasshift + radbiasshift);

    protected static final int alpharadbias = (((int) 1) << alpharadbshift);

    private static final int BIAS_TO_NET_SHIFT = intbiasshift - netbiasshift;

    /*
     * Flat network arrays (reused across frames) --------------------------
     */

    private final int[] netB = new int[netsize];

    private final int[] netG = new int[netsize];

    private final int[] netR = new int[netsize];

    private final int[] netIdx = new int[netsize];

    protected int[] netindex = new int[256];

    protected int[] bias = new int[netsize];

    protected int[] freq = new int[netsize];

    protected int[] radpower = new int[initrad];

    NeuQuant() {
    }

    private void reset() {
        for (int i = 0; i < netsize; i++) {
            int initVal = (i << (netbiasshift + 8)) / netsize;
            netB[i] = initVal;
            netG[i] = initVal;
            netR[i] = initVal;
            netIdx[i] = 0;
            freq[i] = intbias / netsize; /* 1/netsize */
            bias[i] = 0;
        }
    }

    /**
     * Quantizes ARGB pixels and writes the 256-entry RGB palette directly into {@code outRgb}.
     */
    void processPixels(int[] pixels, int pixelCount, int sample, byte[] outRgb) {
        reset();
        learn(pixels, pixelCount, sample);
        unbiasnet();
        inxbuild();
        writeRgbColorMap(outRgb);
    }

    private void writeRgbColorMap(byte[] outRgb) {
        final int[] nB = netB;
        final int[] nG = netG;
        final int[] nR = netR;
        final int[] nIdx = netIdx;
        for (int i = 0; i < netsize; i++) {
            int k = nIdx[i] * 3;
            outRgb[k] = (byte) nR[i];
            outRgb[k + 1] = (byte) nG[i];
            outRgb[k + 2] = (byte) nB[i];
        }
    }

    /*
     * Insertion sort of network and building of netindex[0..255] (to do after
     * unbias)
     * -------------------------------------------------------------------------------
     */
    public void inxbuild() {
        final int[] nB = netB;
        final int[] nG = netG;
        final int[] nR = netR;
        final int[] nIdx = netIdx;
        final int[] netIdxOut = netindex;

        int previouscol = 0;
        int startpos = 0;
        for (int i = 0; i < netsize; i++) {
            int smallpos = i;
            int smallval = nG[i]; /* index on g */
            /* find smallest in i..netsize-1 */
            for (int j = i + 1; j < netsize; j++) {
                if (nG[j] < smallval) { /* index on g */
                    smallpos = j;
                    smallval = nG[j]; /* index on g */
                }
            }
            /* swap i and smallpos entries */
            if (i != smallpos) {
                int tmp = nB[smallpos];
                nB[smallpos] = nB[i];
                nB[i] = tmp;
                tmp = nG[smallpos];
                nG[smallpos] = nG[i];
                nG[i] = tmp;
                tmp = nR[smallpos];
                nR[smallpos] = nR[i];
                nR[i] = tmp;
                tmp = nIdx[smallpos];
                nIdx[smallpos] = nIdx[i];
                nIdx[i] = tmp;
            }
            /* smallval entry is now in position i */
            if (smallval != previouscol) {
                netIdxOut[previouscol] = (startpos + i) >> 1;
                for (int j = previouscol + 1; j < smallval; j++) {
                    netIdxOut[j] = i;
                }
                previouscol = smallval;
                startpos = i;
            }
        }
        netIdxOut[previouscol] = (startpos + maxnetpos) >> 1;
        for (int j = previouscol + 1; j < 256; j++) {
            netIdxOut[j] = maxnetpos; /* really 256 */
        }
    }

    /*
     * Main Learning Loop ------------------
     */
    private void learn(int[] pixels, int pixelCount, int sample) {
        int samplefac = sample;
        if (pixelCount < minPixelCount) {
            samplefac = 1;
        }
        int alphadec = 30 + ((samplefac - 1) / 3);
        int pix = 0;
        int samplepixels = pixelCount / samplefac;
        int delta = samplepixels / ncycles;
        if (delta == 0) {
            delta = 1;
        }
        int alpha = initalpha;
        int radius = initradius;

        int rad = radius >> radiusbiasshift;
        if (rad <= 1) {
            rad = 0;
        }
        if (rad > 0) {
            int radSq = rad * rad;
            for (int i = 0; i < rad; i++) {
                radpower[i] = alpha * (((radSq - i * i) * radbias) / radSq);
            }
        }

        int step;
        if (pixelCount < minPixelCount) {
            step = 1;
        } else if ((pixelCount % prime1) != 0) {
            step = prime1;
        } else if ((pixelCount % prime2) != 0) {
            step = prime2;
        } else if ((pixelCount % prime3) != 0) {
            step = prime3;
        } else {
            step = prime4;
        }

        int countdown = delta;
        for (int i = 0; i < samplepixels; ) {
            int pixel = pixels[pix];
            // Skip fully transparent pixels (alpha == 0) so invisible RGB values (e.g. 0x00000000)
            // do not compete with opaque colors or bias neurons away from the visible palette.
            if ((pixel & 0xff000000) != 0) {
                int b = (pixel & 0xff) << netbiasshift;
                int g = ((pixel >> 8) & 0xff) << netbiasshift;
                int r = ((pixel >> 16) & 0xff) << netbiasshift;
                int j = contest(b, g, r);

                altersingle(alpha, j, b, g, r);
                if (rad != 0) {
                    alterneigh(rad, j, b, g, r); /* alter neighbours */
                }
            }

            pix += step;
            if (pix >= pixelCount) {
                pix -= pixelCount;
            }

            i++;
            if (--countdown == 0) {
                countdown = delta;
                alpha -= alpha / alphadec;
                radius -= radius / radiusdec;
                rad = radius >> radiusbiasshift;
                if (rad <= 1) {
                    rad = 0;
                }
                if (rad > 0) {
                    int radSq = rad * rad;
                    for (int k = 0; k < rad; k++) {
                        radpower[k] = alpha * (((radSq - k * k) * radbias) / radSq);
                    }
                }
            }
        }
    }

    /*
     * Search for BGR values 0..255 (after net is unbiased) and return colour
     * index
     * ----------------------------------------------------------------------------
     */
    public int map(int b, int g, int r) {
        final int[] nB = netB;
        final int[] nG = netG;
        final int[] nR = netR;
        final int[] nIdx = netIdx;

        int bestd = 1000; /* biggest possible dist is 256*3 */
        int best = -1;
        int i = netindex[g]; /* index on g */
        int j = i - 1; /* start at netindex[g] and work outwards */

        while ((i < netsize) || (j >= 0)) {
            if (i < netsize) {
                int dist = nG[i] - g; /* inx key */
                if (dist >= bestd) {
                    i = netsize; /* stop iter */
                } else {
                    if (dist < 0) {
                        dist = -dist;
                    }
                    dist += Math.abs(nB[i] - b);
                    if (dist < bestd) {
                        dist += Math.abs(nR[i] - r);
                        if (dist < bestd) {
                            bestd = dist;
                            best = nIdx[i];
                            if (bestd == 0) {
                                return best;
                            }
                        }
                    }
                    i++;
                }
            }
            if (j >= 0) {
                int dist = g - nG[j]; /* inx key - reverse dif */
                if (dist >= bestd) {
                    j = -1; /* stop iter */
                } else {
                    if (dist < 0) {
                        dist = -dist;
                    }
                    dist += Math.abs(nB[j] - b);
                    if (dist < bestd) {
                        dist += Math.abs(nR[j] - r);
                        if (dist < bestd) {
                            bestd = dist;
                            best = nIdx[j];
                            if (bestd == 0) {
                                return best;
                            }
                        }
                    }
                    j--;
                }
            }
        }
        return best;
    }

    /*
     * Unbias network to give byte values 0..255 and record position i to prepare
     * for sort
     * -----------------------------------------------------------------------------------
     */
    public void unbiasnet() {
        for (int i = 0; i < netsize; i++) {
            netB[i] >>= netbiasshift;
            netG[i] >>= netbiasshift;
            netR[i] >>= netbiasshift;
            netIdx[i] = i; /* record colour no */
        }
    }

    /*
     * Move adjacent neurons by precomputed alpha*(1-((i-j)^2/[r]^2)) in
     * radpower[|i-j|]
     * ---------------------------------------------------------------------------------
     */
    protected void alterneigh(int rad, int i, int b, int g, int r) {
        final int[] nB = netB;
        final int[] nG = netG;
        final int[] nR = netR;
        final int[] rp = radpower;

        int lo = i - rad;
        if (lo < -1) {
            lo = -1;
        }
        int hi = i + rad;
        if (hi > netsize) {
            hi = netsize;
        }

        int j = i + 1;
        int k = i - 1;
        int m = 1;
        while ((j < hi) || (k > lo)) {
            int a = rp[m++];
            if (j < hi) {
                nB[j] -= (a * (nB[j] - b)) / alpharadbias;
                nG[j] -= (a * (nG[j] - g)) / alpharadbias;
                nR[j] -= (a * (nR[j] - r)) / alpharadbias;
                j++;
            }
            if (k > lo) {
                nB[k] -= (a * (nB[k] - b)) / alpharadbias;
                nG[k] -= (a * (nG[k] - g)) / alpharadbias;
                nR[k] -= (a * (nR[k] - r)) / alpharadbias;
                k--;
            }
        }
    }

    /*
     * Move neuron i towards biased (b,g,r) by factor alpha
     * ----------------------------------------------------
     */
    protected void altersingle(int alpha, int i, int b, int g, int r) {
        /* alter hit neuron */
        netB[i] -= (alpha * (netB[i] - b)) / initalpha;
        netG[i] -= (alpha * (netG[i] - g)) / initalpha;
        netR[i] -= (alpha * (netR[i] - r)) / initalpha;
    }

    /*
     * Search for biased BGR values ----------------------------
     */
    protected int contest(int b, int g, int r) {
        /* finds closest neuron (min dist) and updates freq */
        /* finds best neuron (min dist-bias) and returns position */
        /* for frequently chosen neurons, freq[i] is high and bias[i] is negative */
        /* bias[i] = gamma*((1/netsize)-freq[i]) */
        final int[] nB = netB;
        final int[] nG = netG;
        final int[] nR = netR;
        final int[] freqArr = freq;
        final int[] biasArr = bias;

        int bestd = Integer.MAX_VALUE;
        int bestbiasd = Integer.MAX_VALUE;
        int bestpos = -1;
        int bestbiaspos = -1;

        for (int i = 0; i < netsize; i++) {
            int dist = Math.abs(nB[i] - b) + Math.abs(nG[i] - g) + Math.abs(nR[i] - r);
            if (dist < bestd) {
                bestd = dist;
                bestpos = i;
            }
            int biasdist = dist - (biasArr[i] >> BIAS_TO_NET_SHIFT);
            if (biasdist < bestbiasd) {
                bestbiasd = biasdist;
                bestbiaspos = i;
            }
            int betafreq = freqArr[i] >> betashift;
            freqArr[i] -= betafreq;
            biasArr[i] += betafreq << gammashift;
        }
        freqArr[bestpos] += beta;
        biasArr[bestpos] -= betagamma;
        return bestbiaspos;
    }
}
