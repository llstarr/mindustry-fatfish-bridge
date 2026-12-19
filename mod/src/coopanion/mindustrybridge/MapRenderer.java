package coopanion.mindustrybridge;

import arc.math.Mathf;
import mindustry.Vars;
import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.game.Team;
import mindustry.gen.Building;
import mindustry.gen.Groups;
import mindustry.gen.Player;
import mindustry.gen.Unit;
import mindustry.type.Item;
import mindustry.world.Block;
import mindustry.world.Tile;
import mindustry.world.blocks.ConstructBlock.ConstructBuild;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

/**
 * Renders a compact PNG overview of the loaded world for the bridge's /map.png endpoint.
 * Runs on the game thread. Coordinates in the image are Mindustry tile coordinates;
 * the image is north-up (higher tile y is at the top).
 */
public final class MapRenderer{
    private static final int MAX_IMAGE_DIMENSION = 1600;
    private static final Color BACKGROUND = new Color(15, 20, 28);
    private static final Color TEXT = new Color(225, 232, 240);
    private static final Color MUTED = new Color(155, 170, 185);
    private static final Color GRID = new Color(255, 255, 255, 26);
    private static final Color CORE = new Color(255, 205, 70);
    private static final Color PLAYER = new Color(235, 255, 255);
    private static final Color PLAYER_RING = new Color(70, 220, 255);
    private static final Color ENEMY = new Color(255, 75, 75);
    private static final Color ORE = new Color(255, 165, 60);
    private static final Color CONSTRUCTING = new Color(255, 225, 90);

    private MapRenderer(){
    }

    public static byte[] render(String query) throws Exception{
        if(Vars.world == null || Vars.world.width() <= 0 || Vars.world.height() <= 0){
            throw new IllegalStateException("褰撳墠娌℃湁杞藉叆鍦板浘");
        }

        int mapWidth = Vars.world.width();
        int mapHeight = Vars.world.height();
        int requestedScale = clamp(parseInt(query, "scale", 4), 1, 8);
        int radius = parseInt(query, "r", -1);

        int x0 = 0, y0 = 0, x1 = mapWidth - 1, y1 = mapHeight - 1;
        if(radius > 0){
            int cx = parseInt(query, "cx", Integer.MIN_VALUE);
            int cy = parseInt(query, "cy", Integer.MIN_VALUE);
            if(cx == Integer.MIN_VALUE || cy == Integer.MIN_VALUE){
                int[] center = defaultCenter(mapWidth, mapHeight);
                if(cx == Integer.MIN_VALUE) cx = center[0];
                if(cy == Integer.MIN_VALUE) cy = center[1];
            }
            cx = clamp(cx, 0, mapWidth - 1);
            cy = clamp(cy, 0, mapHeight - 1);
            x0 = Math.max(0, cx - radius);
            y0 = Math.max(0, cy - radius);
            x1 = Math.min(mapWidth - 1, cx + radius);
            y1 = Math.min(mapHeight - 1, cy + radius);
        }

        int regionWidth = x1 - x0 + 1;
        int regionHeight = y1 - y0 + 1;
        int scale = requestedScale;
        if(regionWidth * scale > MAX_IMAGE_DIMENSION || regionHeight * scale > MAX_IMAGE_DIMENSION){
            scale = Math.max(1, Math.min(requestedScale, MAX_IMAGE_DIMENSION / Math.max(regionWidth, regionHeight)));
        }

        int mapPxWidth = regionWidth * scale;
        int mapPxHeight = regionHeight * scale;
        int padLeft = 46;
        int padTop = 30;
        int padRight = 10;
        int padBottom = 112;
        int imageWidth = Math.max(padLeft + mapPxWidth + padRight, 460);
        int imageHeight = padTop + mapPxHeight + padBottom;

        BufferedImage image = new BufferedImage(imageWidth, imageHeight, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try{
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(BACKGROUND);
            g.fillRect(0, 0, imageWidth, imageHeight);

            Player player = Vars.player;
            Team playerTeam = player != null ? player.team() : Team.sharded;

            for(int y = y1; y >= y0; y--){
                int py = padTop + (y1 - y) * scale;
                for(int x = x0; x <= x1; x++){
                    int px = padLeft + (x - x0) * scale;
                    Tile tile = Vars.world.tile(x, y);
                    if(tile == null) continue;
                    g.setColor(tileColor(tile, playerTeam));
                    g.fillRect(px, py, scale, scale);
                    if(tile.build != null){
                        g.setColor(new Color(0, 0, 0, 130));
                        g.drawRect(px, py, Math.max(1, scale - 1), Math.max(1, scale - 1));
                        if(tile.build instanceof ConstructBuild){
                            g.setColor(new Color(CONSTRUCTING.getRed(), CONSTRUCTING.getGreen(), CONSTRUCTING.getBlue(), 220));
                            g.drawRect(px, py, Math.max(1, scale - 1), Math.max(1, scale - 1));
                        }
                    }
                }
            }

            drawGridAndLabels(g, x0, y0, x1, y1, padLeft, padTop, scale, mapWidth, mapHeight);

            // Cores are drawn larger than a tile so they remain legible at thumbnail scale.
            for(Building building : Groups.build){
                if(!(building instanceof CoreBuild core)) continue;
                float px = worldToImageX(core.x, x0, padLeft, scale);
                float py = worldToImageY(core.y, y1, padTop, scale);
                float size = Math.max(7f, scale * 1.8f);
                if(!inMap(px, py, x0, y0, x1, y1, padLeft, padTop, scale, size)) continue;
                Color color = core.team == playerTeam ? CORE : brighten(teamColor(core.team), 0.15f);
                g.setColor(new Color(0, 0, 0, 190));
                g.fillRect(Math.round(px - size / 2f), Math.round(py - size / 2f), Math.round(size), Math.round(size));
                g.setColor(color);
                g.fillRect(Math.round(px - size / 2f + 1), Math.round(py - size / 2f + 1), Math.round(size - 2), Math.round(size - 2));
            }

            Unit playerUnit = player != null ? player.unit() : null;
            for(Unit unit : Groups.unit){
                if(unit == null || unit.dead()) continue;
                float px = worldToImageX(unit.x, x0, padLeft, scale);
                float py = worldToImageY(unit.y, y1, padTop, scale);
                float radiusPx = unit == playerUnit ? Math.max(4f, scale * 1.05f) : Math.max(2.4f, scale * 0.7f);
                if(!inMap(px, py, x0, y0, x1, y1, padLeft, padTop, scale, radiusPx)) continue;

                boolean enemy = unit.team != playerTeam && unit.team != Team.derelict;
                Color color = unit == playerUnit ? PLAYER : enemy ? ENEMY : (unit.team == Team.derelict ? Color.GRAY : brighten(teamColor(unit.team), 0.15f));
                g.setColor(new Color(0, 0, 0, 210));
                g.fillOval(Math.round(px - radiusPx - 1), Math.round(py - radiusPx - 1), Math.round((radiusPx + 1) * 2), Math.round((radiusPx + 1) * 2));
                g.setColor(color);
                g.fillOval(Math.round(px - radiusPx), Math.round(py - radiusPx), Math.round(radiusPx * 2), Math.round(radiusPx * 2));
                if(unit == playerUnit){
                    g.setColor(PLAYER_RING);
                    g.drawOval(Math.round(px - radiusPx - 2), Math.round(py - radiusPx - 2), Math.round((radiusPx + 2) * 2), Math.round((radiusPx + 2) * 2));
                }
            }

            g.setColor(new Color(255, 255, 255, 80));
            g.drawRect(padLeft - 1, padTop - 1, mapPxWidth + 1, mapPxHeight + 1);
            drawTitleAndLegend(g, imageWidth, imageHeight, mapWidth, mapHeight, x0, y0, x1, y1, scale, playerTeam);
        }finally{
            g.dispose();
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if(!ImageIO.write(image, "png", out)){
            throw new IllegalStateException("PNG writer unavailable");
        }
        return out.toByteArray();
    }

    private static void drawGridAndLabels(Graphics2D g, int x0, int y0, int x1, int y1, int padLeft, int padTop, int scale, int mapWidth, int mapHeight){
        int maxRegion = Math.max(x1 - x0 + 1, y1 - y0 + 1);
        int step = maxRegion > 120 ? 20 : maxRegion > 50 ? 10 : maxRegion > 20 ? 5 : 2;

        int mapPxWidth = (x1 - x0 + 1) * scale;
        int mapPxHeight = (y1 - y0 + 1) * scale;
        g.setColor(GRID);
        for(int x = ((x0 + step - 1) / step) * step; x <= x1; x += step){
            int px = padLeft + (x - x0) * scale;
            g.drawLine(px, padTop, px, padTop + mapPxHeight);
        }
        for(int y = ((y0 + step - 1) / step) * step; y <= y1; y += step){
            int py = padTop + (y1 - y) * scale;
            g.drawLine(padLeft, py, padLeft + mapPxWidth, py);
        }

        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
        g.setColor(MUTED);
        FontMetrics fm = g.getFontMetrics();
        for(int x = ((x0 + step - 1) / step) * step; x <= x1; x += step){
            String label = String.valueOf(x);
            int px = padLeft + (x - x0) * scale + scale / 2;
            g.drawString(label, px - fm.stringWidth(label) / 2, padTop - 6);
        }
        for(int y = ((y0 + step - 1) / step) * step; y <= y1; y += step){
            String label = String.valueOf(y);
            int py = padTop + (y1 - y) * scale + scale / 2 + fm.getAscent() / 2 - 2;
            g.drawString(label, padLeft - 6 - fm.stringWidth(label), py);
        }
    }

    private static void drawTitleAndLegend(Graphics2D g, int imageWidth, int imageHeight, int mapWidth, int mapHeight, int x0, int y0, int x1, int y1, int scale, Team playerTeam){
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 12));
        g.setColor(TEXT);
        int legendTop = imageHeight - 70;
        String title = "Mindustry " + mapWidth + "x" + mapHeight + " tiles  |  x " + x0 + ".." + x1 + "  y " + y0 + ".." + y1 + "  |  " + scale + " px/tile  |  top = higher y";
        g.drawString(title, 8, 14);

        int[] cursor = {8, legendTop};
        drawLegendItem(g, imageWidth, cursor, CORE, true, "Core");
        drawLegendItem(g, imageWidth, cursor, PLAYER, false, "Player unit");
        drawLegendItem(g, imageWidth, cursor, ENEMY, false, "Enemy");
        drawLegendItem(g, imageWidth, cursor, brighten(teamColor(playerTeam), 0.15f), true, "Building (team color)");
        drawLegendItem(g, imageWidth, cursor, oreColor(Items.copper), true, "Copper");
        drawLegendItem(g, imageWidth, cursor, oreColor(Items.lead), true, "Lead");
        drawLegendItem(g, imageWidth, cursor, oreColor(Items.coal), true, "Coal");
        drawLegendItem(g, imageWidth, cursor, oreColor(Items.sand), true, "Sand");
        drawLegendItem(g, imageWidth, cursor, oreColor(Items.titanium), true, "Titanium");
        drawLegendItem(g, imageWidth, cursor, oreColor(Items.scrap), true, "Scrap");
        drawLegendItem(g, imageWidth, cursor, oreColor(Items.thorium), true, "Thorium");
        drawLegendItem(g, imageWidth, cursor, CONSTRUCTING, true, "Constructing");
        drawLegendItem(g, imageWidth, cursor, Color.GRAY, true, "Wall");
        g.setColor(MUTED);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
        g.drawString("Zoom: scale=1..8 px/tile, r=<tile radius> with cx,cy to crop; default full map.", 8, imageHeight - 10);
    }

    private static void drawLegendItem(Graphics2D g, int imageWidth, int[] cursor, Color color, boolean square, String label){
        int x = cursor[0];
        int y = cursor[1];
        int swatch = 10;
        int textX = x + swatch + 5;
        Font font = new Font(Font.SANS_SERIF, Font.PLAIN, 11);
        g.setFont(font);
        FontMetrics fm = g.getFontMetrics();
        int needed = swatch + 5 + fm.stringWidth(label) + 16;
        if(x > 8 && textX + fm.stringWidth(label) + 8 > imageWidth - 8){
            x = 8;
            y += 16;
        }
        g.setColor(new Color(0, 0, 0, 180));
        g.fillRect(x - 1, y - 1, swatch + 2, swatch + 2);
        g.setColor(color);
        if(square){
            g.fillRect(x, y, swatch, swatch);
        }else{
            g.fillOval(x, y, swatch, swatch);
        }
        g.setColor(TEXT);
        g.drawString(label, x + swatch + 5, y + swatch - 1);
        cursor[0] = x + needed;
        cursor[1] = y;
    }

    private static boolean inMap(float px, float py, int x0, int y0, int x1, int y1, int padLeft, int padTop, int scale, float margin){
        float minX = padLeft - margin;
        float minY = padTop - margin;
        float maxX = padLeft + (x1 - x0 + 1) * scale + margin;
        float maxY = padTop + (y1 - y0 + 1) * scale + margin;
        return px >= minX && px <= maxX && py >= minY && py <= maxY;
    }

    private static float worldToImageX(float worldX, int x0, int padLeft, int scale){
        return padLeft + (worldX / Vars.tilesize - x0) * scale;
    }

    private static float worldToImageY(float worldY, int y1, int padTop, int scale){
        return padTop + (y1 + 1 - worldY / Vars.tilesize) * scale;
    }

    public static Item oreAt(Tile tile){
        if(tile == null) return null;
        Block floor = tile.floor();
        Item drop = floor != null ? floor.itemDrop : null;
        if(drop == null){
            Block overlay = tile.overlay();
            drop = overlay != null ? overlay.itemDrop : null;
        }
        return drop;
    }

    private static Color oreColor(Item item){
        if(item == null) return ORE;
        return switch(item.name){
            case "copper" -> new Color(255, 145, 55);
            case "lead" -> new Color(188, 112, 255);
            case "coal" -> new Color(236, 238, 242);
            case "sand" -> new Color(244, 214, 130);
            case "titanium" -> new Color(70, 220, 235);
            case "scrap" -> new Color(160, 230, 80);
            case "thorium" -> new Color(255, 110, 200);
            default -> brighten(toAwt(item.color, ORE), 0.2f);
        };
    }

    private static Color tileColor(Tile tile, Team playerTeam){
        Block floor = tile.floor();
        Color base = toAwt(floor != null ? floor.mapColor : null, new Color(40, 50, 40));
        Item drop = oreAt(tile);
        Block overlay = tile.overlay();
        if(drop != null){
            base = mix(base, oreColor(drop), 0.88f);
        }else if(overlay != null && overlay != Blocks.air){
            base = mix(base, toAwt(overlay.mapColor, base), 0.45f);
        }

        Building building = tile.build;
        if(building != null){
            if(building instanceof CoreBuild){
                return building.team == playerTeam ? CORE : brighten(teamColor(building.team), 0.15f);
            }
            if(building instanceof ConstructBuild){
                return mix(teamColor(building.team), CONSTRUCTING, 0.4f);
            }
            if(building.team == Team.derelict) return new Color(125, 128, 132);
            return brighten(teamColor(building.team), 0.15f);
        }

        Block block = tile.block();
        if(block != null && block != Blocks.air && block.isStatic()){
            return brighten(toAwt(block.mapColor, new Color(105, 110, 115)), 0.05f);
        }
        return base;
    }

    private static Color teamColor(Team team){
        if(team == null) return Color.GRAY;
        return toAwt(team.color, Color.GRAY);
    }

    private static Color toAwt(arc.graphics.Color color, Color fallback){
        if(color == null) return fallback;
        return new Color(
            clamp((int)(color.r * 255f), 0, 255),
            clamp((int)(color.g * 255f), 0, 255),
            clamp((int)(color.b * 255f), 0, 255));
    }

    private static Color mix(Color a, Color b, float amount){
        float t = Math.max(0f, Math.min(1f, amount));
        return new Color(
            Math.round(a.getRed() * (1f - t) + b.getRed() * t),
            Math.round(a.getGreen() * (1f - t) + b.getGreen() * t),
            Math.round(a.getBlue() * (1f - t) + b.getBlue() * t));
    }

    private static Color brighten(Color color, float amount){
        return mix(color, Color.WHITE, amount);
    }

    private static int[] defaultCenter(int mapWidth, int mapHeight){
        Player player = Vars.player;
        if(player != null){
            Unit unit = player.unit();
            if(unit != null && !unit.dead()){
                return new int[]{
                    clamp((int)Math.floor(unit.x / Vars.tilesize), 0, mapWidth - 1),
                    clamp((int)Math.floor(unit.y / Vars.tilesize), 0, mapHeight - 1)
                };
            }
            if(player.team() != null){
                CoreBuild core = player.team().core();
                if(core != null){
                    return new int[]{clamp(core.tileX(), 0, mapWidth - 1), clamp(core.tileY(), 0, mapHeight - 1)};
                }
            }
        }
        return new int[]{mapWidth / 2, mapHeight / 2};
    }

    private static int parseInt(String query, String name, int fallback){
        if(query == null || query.isEmpty()) return fallback;
        for(String part : query.split("&")){
            int eq = part.indexOf('=');
            String key = eq < 0 ? part : part.substring(0, eq);
            if(!key.equals(name)) continue;
            String value = eq < 0 ? "" : URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8);
            try{
                return Integer.parseInt(value.trim());
            }catch(NumberFormatException e){
                return fallback;
            }
        }
        return fallback;
    }

    private static int clamp(int value, int min, int max){
        return Math.max(min, Math.min(max, value));
    }
}

