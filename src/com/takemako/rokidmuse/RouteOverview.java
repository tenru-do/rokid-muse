package com.takemako.rokidmuse;

/** Fits a route into a Web-Mercator camera. */
final class RouteOverview {
    final double latitude;
    final double longitude;
    final int zoom;

    RouteOverview(double latitude, double longitude, int zoom) {
        this.latitude = latitude;
        this.longitude = longitude;
        this.zoom = zoom;
    }

    static double x(double longitude) {
        return (longitude + 180.0) / 360.0;
    }

    static double y(double latitude) {
        double radians = Math.toRadians(Math.max(-85.0, Math.min(85.0, latitude)));
        return (1.0 - Math.log(Math.tan(radians) + 1.0 / Math.cos(radians)) / Math.PI) / 2.0;
    }

    static RouteOverview fit(
            double[][] points, double latitude, double longitude, int width, int height, int padding) {
        double minX = x(longitude);
        double maxX = minX;
        double minY = y(latitude);
        double maxY = minY;
        if (points != null) {
            for (double[] point : points) {
                if (point == null || point.length < 2) continue;
                if (Double.isNaN(point[0]) || Double.isNaN(point[1])) continue;
                double px = x(point[1]);
                double py = y(point[0]);
                minX = Math.min(minX, px);
                maxX = Math.max(maxX, px);
                minY = Math.min(minY, py);
                maxY = Math.max(maxY, py);
            }
        }
        int zoom = 16;
        while (zoom > 1
                && ((maxX - minX) * 256 * (1 << zoom) > Math.max(1, width - 2 * padding)
                        || (maxY - minY) * 256 * (1 << zoom) > Math.max(1, height - 2 * padding))) {
            zoom--;
        }
        double centerY = (minY + maxY) / 2.0;
        return new RouteOverview(
                Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1.0 - 2.0 * centerY)))),
                (minX + maxX) / 2.0 * 360.0 - 180.0,
                zoom);
    }
}
